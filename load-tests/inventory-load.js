// k6 load test of the ms-inventory read API through the API Gateway (V-05, RNF-05): 100 logistics users read the
// inventory for 5 minutes. Mix per turn: 40 % aggregated stock, 20 % dashboard summary, 30 % a page of units (half of
// them filtered), 10 % thresholds. Reads only: the units of the environment are not changed.
//
//   make load-inventory                    100 VUs, 1 min ramp + 5 min, p95 < 1.5 s, errors < 1 %, shed < 5 %
//   make load-inventory SHORT=true         10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), the same limits
//   VUS=50 DURATION=2m make load-inventory other size
//
// Needs the stack with the compose profile `inventory`. Environment: BASE_URL (the gateway, default
// http://localhost:8000; GATEWAY_URL also works), KEYCLOAK_URL, REALM, KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD
// (setup creates and teardown deletes a client and the users), VUS, DURATION (time at full load), SHORT.
//
// The logistics users, their client and their clean-up are the ones of the cold-chain scripts (lib/coldchain.js, client
// yawar-load-cc, users load-cc-*): never run this script and a cold-chain load at the same time on one realm. A killed
// run is cleaned with `make load-coldchain-clean`.
//
// The limits are those of the other dashboards: p95 < 1.5 s, below the gateway's own cut at 2 s; errors (anything but
// 200 or the bulkhead's 503) < 1 %; the bulkhead's 503 (load shedding, Retry-After) is counted apart and may not exceed
// 5 % of the requests.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 100);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 1500;

const errors = new Rate('inventory_errors');            // anything but 200 or a bulkhead 503
const shed = new Rate('inventory_shed');                // the 503 of the gateway's bulkhead
const otherUnavailable = new Counter('inventory_other_503');
const rateLimited = new Counter('inventory_rate_limited');

const BLOOD_TYPES = ['O_NEG', 'O_POS', 'A_NEG', 'A_POS', 'B_NEG', 'B_POS', 'AB_NEG', 'AB_POS'];
const STATUSES = ['QUARANTINE', 'AVAILABLE', 'RESERVED'];
const pick = (list) => list[Math.floor(Math.random() * list.length)];

export const options = {
  scenarios: {
    load: {
      executor: 'ramping-vus', startVUs: 0, gracefulRampDown: '10s',
      stages: [{ duration: RAMP, target: VUS }, { duration: HOLD, target: VUS }, { duration: '10s', target: 0 }],
    },
  },
  setupTimeout: '15m',
  teardownTimeout: '5m',
  thresholds: {
    [DURATION_KEY]: [`p(95)<${P95_MS}`],
    inventory_errors: ['rate<0.01'],
    inventory_shed: ['rate<0.05'],
    inventory_other_503: ['count==0'],            // a breaker or service 503 is an outage, not load shedding
    [REQS_KEY]: ['count>0'],                      // a run that sent nothing must not pass
    checks: ['rate>0.99'],
    token_refresh_failures: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

/** Waits until the inventory route answers 200 three times in a row (the service registers in Eureka after it starts). */
function awaitInventory(token) {
  let successes = 0;
  for (let i = 0; i < 90 && successes < 3; i++) {
    const res = http.get(`${c.BASE_URL}/api/v1/stock/summary`, { headers: c.bearer(token) });
    successes = res.status === 200 ? successes + 1 : 0;
    if (successes < 3) sleep(2);
  }
  if (successes < 3) {
    throw new Error('GET /api/v1/stock/summary never answered 200: start the compose profile inventory');
  }
}

export function setup() {
  c.guard();
  const ctx = { clientUuid: null, userIds: [] };
  const created = [];
  const secret = c.rand(16);
  try {
    c.deleteStale();
    ctx.clientUuid = c.createClient(secret);
    c.createLogisticsUsers(VUS, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    const sessions = c.loginAll(created, secret);
    awaitInventory(sessions[0].access);
    return { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, sessions, startedAt: Date.now() };
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    c.cleanup(ctx);   // teardown() does not run when setup() fails
    throw e;
  }
}

function get(token, path, api, route) {
  const res = http.get(`${c.BASE_URL}${path}`, {
    headers: c.bearer(token),
    tags: { gw: 'yes', api, name: route },
    responseCallback: http.expectedStatuses(200),
  });
  const bulkhead = c.isBulkheadRejection(res);
  shed.add(bulkhead);
  errors.add(res.status !== 200 && !bulkhead);
  if (res.status === 503 && !bulkhead) otherUnavailable.add(1);
  if (res.status === 429) rateLimited.add(1);
  if (!bulkhead) {
    check(res, { [`${api}: 200`]: (r) => r.status === 200 });
  }
  return res;
}

export default function (data) {
  const token = c.vuToken(data);
  if (token === null) {
    sleep(c.THINK_TIME_S);
    return;
  }
  const r = Math.random();
  if (r < 0.40) {
    const filter = Math.random() < 0.5 ? `?bloodType=${pick(BLOOD_TYPES)}` : '';
    get(token, `/api/v1/stock${filter}`, 'stock', '/api/v1/stock');
  } else if (r < 0.60) {
    get(token, '/api/v1/stock/summary', 'summary', '/api/v1/stock/summary');
  } else if (r < 0.90) {
    const filter = Math.random() < 0.5 ? `&status=${pick(STATUSES)}` : '&expiringWithinDays=7';
    get(token, `/api/v1/units?page=0&size=20${filter}`, 'units', '/api/v1/units');
  } else {
    get(token, '/api/v1/thresholds', 'thresholds', '/api/v1/thresholds');
  }
  sleep(c.THINK_TIME_S);
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'inventory-load', {
    title: `ms-inventory read API load test, ${VUS} users`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'inventory_errors',
    failedLabel: 'Errors (anything but 200 or a bulkhead 503)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'inventory_shed' }],
    counters: [
      { label: '503 that is not the bulkhead (expected: 0)', metric: 'inventory_other_503' },
      { label: '429 rate limited', metric: 'inventory_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
