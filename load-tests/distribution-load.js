// k6 load test of the ms-distribution API through the API Gateway (V-05, RNF-05): 50 hospital users ask for blood for
// 5 minutes. Each turn creates a request (Idempotency-Key, 5 % of them sent twice), reads it, lists the own requests and
// cancels it with If-Match, so the units that ms-inventory reserved go back to the stock.
//
//   make load-distribution                    50 VUs, 1 min ramp + 5 min, p95 < 1.5 s, errors < 1 %, shed < 5 %
//   make load-distribution SHORT=true         10 VUs, 10 s ramp + 30 s (smoke), the same limits
//   VUS=20 DURATION=2m make load-distribution other size
//
// It WRITES: run it only against an environment whose stock may be reserved for a moment (local or qa, never production).
// The requests stay in distribution_db as CANCELLED, all of the hospital `load-test`.
//
// Needs the stack with the compose profiles `inventory` and `distribution`, and the routes of /api/v1/requests in the API
// Gateway. Environment: BASE_URL, KEYCLOAK_URL, REALM, KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD, VUS, DURATION,
// SHORT, as the other scripts. The users, their client and their clean-up are the ones of lib/coldchain.js: never run two
// of these scripts at once on one realm. A killed run is cleaned with `make load-coldchain-clean`.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 50);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 1500;
const HOSPITAL = 'load-test';
const REQUESTS = '/api/v1/requests';

const errors = new Rate('distribution_errors');         // an answer the contract does not expect, but for a bulkhead 503
const shed = new Rate('distribution_shed');             // the 503 of the gateway's bulkhead
const duplicated = new Counter('distribution_duplicates');   // a repeated key that created a second request
const notCancelled = new Counter('distribution_not_cancelled');

const BLOOD_TYPES = ['O_NEG', 'O_POS', 'A_NEG', 'A_POS', 'B_NEG', 'B_POS', 'AB_NEG', 'AB_POS'];
const PRIORITIES = ['ROUTINE', 'ROUTINE', 'ROUTINE', 'URGENT', 'URGENT', 'EMERGENCY'];
const pick = (list) => list[Math.floor(Math.random() * list.length)];

export const options = {
  scenarios: {
    load: {
      executor: 'ramping-vus', startVUs: 0, gracefulRampDown: '15s',
      stages: [{ duration: RAMP, target: VUS }, { duration: HOLD, target: VUS }, { duration: '10s', target: 0 }],
    },
  },
  setupTimeout: '15m',
  teardownTimeout: '5m',
  thresholds: {
    [DURATION_KEY]: [`p(95)<${P95_MS}`],
    distribution_errors: ['rate<0.01'],
    distribution_shed: ['rate<0.05'],
    distribution_duplicates: ['count==0'],
    [REQS_KEY]: ['count>0'],                      // a run that sent nothing must not pass
    checks: ['rate>0.99'],
    token_refresh_failures: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  c.guard();
  const ctx = { clientUuid: null, userIds: [] };
  const created = [];
  const secret = c.rand(16);
  try {
    c.deleteStale();
    // The hospital is the claim `site`. In the realm it comes from the Active Directory; the temporary client writes it.
    ctx.clientUuid = c.createClient(secret, { site: HOSPITAL });
    c.createUsers('hospital', VUS, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    const sessions = c.loginAll(created, secret);
    awaitRoute(sessions[0].access);
    return { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, sessions, startedAt: Date.now() };
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    c.cleanup(ctx);   // teardown() does not run when setup() fails
    throw e;
  }
}

/** Waits until the route answers 200 three times in a row (the service registers in Eureka after it starts). */
function awaitRoute(token) {
  let successes = 0;
  for (let i = 0; i < 90 && successes < 3; i++) {
    const res = http.get(`${c.BASE_URL}${REQUESTS}?size=1`, { headers: c.bearer(token) });
    successes = res.status === 200 ? successes + 1 : 0;
    if (successes < 3) sleep(2);
  }
  if (successes < 3) {
    throw new Error(`GET ${REQUESTS} never answered 200: start the compose profile distribution and check the route`);
  }
}

/** Sends one call and records it; returns the answer, or null when it is not one of `expected`. */
function call(method, path, body, headers, api, name, expected) {
  const res = http.request(method, `${c.BASE_URL}${path}`, body, {
    headers, tags: { gw: 'yes', api, name }, responseCallback: http.expectedStatuses(...expected),
  });
  const bulkhead = c.isBulkheadRejection(res);
  const ok = expected.indexOf(res.status) >= 0;
  shed.add(bulkhead);
  errors.add(!ok && !bulkhead);
  if (!bulkhead) {
    check(res, { [`${api}: ${expected.join(' or ')}`]: () => ok });
  }
  return ok ? res : null;
}

const read = (token, id) =>
  call('GET', `${REQUESTS}/${id}`, null, c.bearer(token), 'detail', `${REQUESTS}/{id}`, [200]);

/** Reads the current version and cancels with it; 412 (ms-inventory answered in between) is repeated. */
function cancel(token, id) {
  for (let attempt = 0; attempt < 3; attempt++) {
    const current = read(token, id);
    if (current === null) return;
    if (['PENDING', 'RESERVED'].indexOf(current.json('status')) < 0) return;   // REJECTED: no stock of that type
    const headers = c.bearer(token, { 'If-Match': `"${current.json('version')}"` });
    const res = call('POST', `${REQUESTS}/${id}/cancel`, null, headers, 'cancel', `${REQUESTS}/{id}/cancel`,
      [200, 409, 412]);
    if (res !== null && res.status === 200) return;
  }
  notCancelled.add(1);
}

export default function (data) {
  const token = c.vuToken(data);
  if (token === null) {
    sleep(c.THINK_TIME_S);
    return;
  }
  const body = JSON.stringify({ bloodType: pick(BLOOD_TYPES), component: 'RBC', quantity: 1, priority: pick(PRIORITIES) });
  const headers = c.bearer(token, Object.assign({ 'Idempotency-Key': c.rand(16) }, c.JSON_TYPE));
  const created = call('POST', REQUESTS, body, headers, 'create', REQUESTS, [202]);
  sleep(c.THINK_TIME_S);
  if (created === null) return;
  const id = created.json('id');
  if (Math.random() < 0.05) {
    const again = call('POST', REQUESTS, body, headers, 'create', REQUESTS, [202]);
    if (again !== null && again.json('id') !== id) duplicated.add(1);
    sleep(c.THINK_TIME_S);
  }
  call('GET', `${REQUESTS}?page=0&size=20`, null, c.bearer(token), 'list', REQUESTS, [200]);
  sleep(c.THINK_TIME_S);
  cancel(token, id);
  sleep(2 * c.THINK_TIME_S);   // cancel() makes at least two calls: 60 a minute per user is the limit of the gateway
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'distribution-load', {
    title: `ms-distribution requests load test, ${VUS} hospital users`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'distribution_errors',
    failedLabel: 'Errors (an answer the contract does not expect, but for a bulkhead 503)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'distribution_shed' }],
    counters: [
      { label: 'Repeated keys that created a second request (expected: 0)', metric: 'distribution_duplicates' },
      { label: 'Requests left without cancelling', metric: 'distribution_not_cancelled' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
