// k6 load test of the ms-analytics read API through the API Gateway (V-05, RNF-05): 100 people of logistics with the
// dashboard open. Mix per turn: 50 % the dashboard of the last 30 days, 20 % the expiry risk, 20 % the forecast of the
// fictitious data, 10 % the report of the last week as CSV. It trains nothing and writes nothing.
//
//   make load-analytics                    100 VUs, 1 min ramp + 5 min, p95 < 2 s, errors < 1 %, shed < 5 %
//   make load-analytics SHORT=true         10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), the same limits
//   VUS=20 DURATION=2m make load-analytics other size
//
// Needs the stack with the compose profile `analytics`. The environment, the temporary client and the users are those of
// inventory-load.js: never run two of these scripts at once on one realm; a killed run is cleaned with
// `make load-coldchain-clean`.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Rate } from 'k6/metrics';
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 100);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 2000;
const BASE = '/api/v1/analytics';

const errors = new Rate('analytics_errors');        // an answer the contract does not expect, but for a bulkhead 503
const shed = new Rate('analytics_shed');            // the 503 of the gateway's bulkhead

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
    analytics_errors: ['rate<0.01'],
    analytics_shed: ['rate<0.05'],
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
    const res = http.get(`${c.BASE_URL}${BASE}/models`, { headers: c.bearer(token) });
    successes = res.status === 200 ? successes + 1 : 0;
    if (successes < 3) sleep(2);
  }
  if (successes < 3) {
    throw new Error(`GET ${BASE}/models never answered 200: start the compose profile analytics`);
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
    c.createUsers('logistics', VUS, created);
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

/** The local date (America/Guayaquil, UTC-5 all year) of some days ago, as the API wants it. */
function day(ago) {
  return new Date(Date.now() - 5 * 3600 * 1000 - ago * 86400 * 1000).toISOString().slice(0, 10);
}

function read(token, path, api) {
  const res = http.get(`${c.BASE_URL}${BASE}${path}`, {
    headers: c.bearer(token), tags: { gw: 'yes', api, name: `${BASE}${path.split('?')[0]}` },
    responseCallback: http.expectedStatuses(200),
  });
  const bulkhead = c.isBulkheadRejection(res);
  shed.add(bulkhead);
  errors.add(res.status !== 200 && !bulkhead);
  if (!bulkhead) check(res, { [`${api}: 200`]: (r) => r.status === 200 });
}

export default function (data) {
  const token = c.vuToken(data);
  if (token === null) {
    sleep(c.THINK_TIME_S);
    return;
  }
  const r = Math.random();
  if (r < 0.50) read(token, `/dashboard?from=${day(29)}&to=${day(0)}`, 'dashboard');
  else if (r < 0.70) read(token, '/expiry-risk', 'expiry-risk');
  else if (r < 0.90) read(token, '/forecasts?dataset=DEMO', 'forecasts');
  else read(token, `/reports?format=csv&from=${day(6)}&to=${day(0)}`, 'report');
  sleep(c.THINK_TIME_S);
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'analytics-load', {
    title: `ms-analytics API load test, ${VUS} people`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'analytics_errors',
    failedLabel: 'Errors (an answer the contract does not expect)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'analytics_shed' }],
    counters: [{ label: 'Token refresh failures', metric: 'token_refresh_failures' }],
  });
}
