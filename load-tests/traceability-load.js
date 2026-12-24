// k6 load test of the ms-traceability read API through the API Gateway (V-05, RNF-05): 50 auditors read the ledger and
// the units. Mix per turn: 45 % a page of events (half of them filtered), 35 % a page of units, 15 % the chain of a
// unit, 5 % the check of the hash chain. Reads only: nothing is written in the ledger by this script.
//
//   make load-traceability                    50 VUs, 1 min ramp + 5 min, p95 < 1.5 s, errors < 1 %, shed < 5 %
//   make load-traceability SHORT=true         10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), the same limits
//   VUS=20 DURATION=2m make load-traceability other size
//
// Needs the stack with the compose profile `traceability`. The environment, the temporary client and the users are those
// of inventory-load.js: never run two of these scripts at once on one realm; a killed run is cleaned with
// `make load-coldchain-clean`.
//
// Without units in the ledger the chain of a unit is asked for an id that nobody knows, and its 404 is the right answer.
import http from 'k6/http';
import { check, sleep } from 'k6';
import { Counter, Rate } from 'k6/metrics';
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 50);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 1500;
const BASE = '/api/v1/traceability';
const UNKNOWN_UNIT = '00000000-0000-4000-8000-000000000000';

const errors = new Rate('traceability_errors');         // an answer the contract does not expect, but for a bulkhead 503
const shed = new Rate('traceability_shed');             // the 503 of the gateway's bulkhead
const brokenChain = new Counter('traceability_broken_chain');

const TYPES = ['donors.donor.registered', 'donors.eligibility.changed', 'appointments.appointment.booked'];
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
    traceability_errors: ['rate<0.01'],
    traceability_shed: ['rate<0.05'],
    traceability_broken_chain: ['count==0'],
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
    const res = http.get(`${c.BASE_URL}${BASE}/units?size=1`, { headers: c.bearer(token) });
    successes = res.status === 200 ? successes + 1 : 0;
    if (successes < 3) sleep(2);
  }
  if (successes < 3) {
    throw new Error(`GET ${BASE}/units never answered 200: start the compose profile traceability`);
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
    c.createUsers('auditor', VUS, created);
    created.forEach((u) => u.id && ctx.userIds.push(u.id));
    const sessions = c.loginAll(created, secret);
    awaitRoute(sessions[0].access);
    const units = http.get(`${c.BASE_URL}${BASE}/units?size=50`, { headers: c.bearer(sessions[0].access) })
      .json().items.map((u) => u.unitId);
    return { secret, clientUuid: ctx.clientUuid, userIds: ctx.userIds, sessions, units, startedAt: Date.now() };
  } catch (e) {
    created.forEach((u) => u.id && ctx.userIds.indexOf(u.id) < 0 && ctx.userIds.push(u.id));
    c.cleanup(ctx);   // teardown() does not run when setup() fails
    throw e;
  }
}

function get(token, path, api, route, expected) {
  const res = http.get(`${c.BASE_URL}${path}`, {
    headers: c.bearer(token), tags: { gw: 'yes', api, name: route },
    responseCallback: http.expectedStatuses(expected),
  });
  const bulkhead = c.isBulkheadRejection(res);
  shed.add(bulkhead);
  errors.add(res.status !== expected && !bulkhead);
  if (!bulkhead) check(res, { [`${api}: ${expected}`]: (r) => r.status === expected });
  return res;
}

export default function (data) {
  const token = c.vuToken(data);
  if (token === null) {
    sleep(c.THINK_TIME_S);
    return;
  }
  const r = Math.random();
  if (r < 0.45) {
    const filter = Math.random() < 0.5 ? `&eventType=${pick(TYPES)}` : '';
    get(token, `${BASE}/events?page=0&size=20${filter}`, 'events', `${BASE}/events`, 200);
  } else if (r < 0.80) {
    get(token, `${BASE}/units?page=0&size=20`, 'units', `${BASE}/units`, 200);
  } else if (r < 0.95) {
    const known = data.units.length > 0;
    get(token, `${BASE}/units/${known ? pick(data.units) : UNKNOWN_UNIT}`, 'chain', `${BASE}/units/{id}`, known ? 200 : 404);
  } else {
    const res = get(token, `${BASE}/integrity`, 'integrity', `${BASE}/integrity`, 200);
    if (res.status === 200 && res.json('valid') !== true) brokenChain.add(1);
  }
  sleep(c.THINK_TIME_S);
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'traceability-load', {
    title: `ms-traceability read API load test, ${VUS} auditors`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'traceability_errors',
    failedLabel: 'Errors (an answer the contract does not expect)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'traceability_shed' }],
    counters: [
      { label: 'Checks that found the hash chain broken (expected: 0)', metric: 'traceability_broken_chain' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
