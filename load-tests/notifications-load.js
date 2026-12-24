// k6 load test of the ms-notifications API through the API Gateway (V-05, RNF-05): 50 people with the app open. Mix per
// turn: 50 % the number of the bell, 35 % the inbox, 10 % the unread messages, 5 % mark all as read. Nobody is written to:
// the script creates no event, so no message goes out.
//
//   make load-notifications                    50 VUs, 1 min ramp + 5 min, p95 < 1.5 s, errors < 1 %, shed < 5 %
//   make load-notifications SHORT=true         10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), the same limits
//   VUS=20 DURATION=2m make load-notifications other size
//
// Needs the stack with the compose profile `notifications`. The people are logistics users, who share the messages of
// their role. The environment, the temporary client and the users are those of inventory-load.js: never run two of these
// scripts at once on one realm; a killed run is cleaned with `make load-coldchain-clean`.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate } from 'k6/metrics';
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 50);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 1500;
const BASE = '/api/v1/notifications';

const errors = new Rate('notifications_errors');        // an answer the contract does not expect, but for a bulkhead 503
const shed = new Rate('notifications_shed');            // the 503 of the gateway's bulkhead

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
    notifications_errors: ['rate<0.01'],
    notifications_shed: ['rate<0.05'],
    [REQS_KEY]: ['count>0'],                      // a run that sent nothing must not pass
    checks: ['rate>0.99'],
    token_refresh_failures: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

/** Waits until the route answers 200 three times in a row (the service registers in Eureka after it starts). */
function awaitRoute(token) {
  let successes = 0;
  for (let i = 0; i < 90 && successes < 3; i++) {
    const res = http.get(`${c.BASE_URL}${BASE}/unread-count`, { headers: c.bearer(token) });
    successes = res.status === 200 ? successes + 1 : 0;
    if (successes < 3) sleep(2);
  }
  if (successes < 3) {
    throw new Error(`GET ${BASE}/unread-count never answered 200: start the compose profile notifications`);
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
    awaitRoute(sessions[0].access);
    return { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, sessions, startedAt: Date.now() };
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    c.cleanup(ctx);   // teardown() does not run when setup() fails
    throw e;
  }
}

function call(token, method, path, api, expected) {
  const res = http.request(method, `${c.BASE_URL}${BASE}${path}`, null, {
    headers: c.bearer(token), tags: { gw: 'yes', api, name: `${BASE}${path.split('?')[0]}` },
    responseCallback: http.expectedStatuses(expected),
  });
  const bulkhead = c.isBulkheadRejection(res);
  shed.add(bulkhead);
  errors.add(res.status !== expected && !bulkhead);
  if (!bulkhead) check(res, { [`${api}: ${expected}`]: (r) => r.status === expected });
}

export default function (data) {
  const token = c.vuToken(data);
  if (token === null) {
    sleep(c.THINK_TIME_S);
    return;
  }
  const r = Math.random();
  if (r < 0.50) call(token, 'GET', '/unread-count', 'bell', 200);
  else if (r < 0.85) call(token, 'GET', '?page=0&size=20', 'inbox', 200);
  else if (r < 0.95) call(token, 'GET', '?unread=true&page=0&size=20', 'unread', 200);
  else call(token, 'POST', '/read-all', 'read all', 204);
  sleep(c.THINK_TIME_S);
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'notifications-load', {
    title: `ms-notifications API load test, ${VUS} people`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'notifications_errors',
    failedLabel: 'Errors (an answer the contract does not expect)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'notifications_shed' }],
    counters: [{ label: 'Token refresh failures', metric: 'token_refresh_failures' }],
  });
}
