// k6 load test of the ms-cold-chain dashboard API through the API Gateway (V-05, RNF-05): 100 logistics users read the
// fleet for 5 minutes: the list of fridges, the summary, one fridge, its readings and its excursions (lib/coldchain.js).
// `make load-coldchain` runs it while the simulator ingests readings in the background (load-tests/coldchain.sh), which is
// the realistic case: the dashboard reads while the pipeline writes.
//
//   make load-coldchain                    100 VUs, 1 min ramp + 5 min, p95 < 1.5 s, errors < 1 %, shed < 5 %
//   make load-coldchain SHORT=true         10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), the same limits
//   VUS=50 DURATION=2m make load-coldchain other size
//
// Environment: BASE_URL (the gateway, default http://localhost:8000; GATEWAY_URL also works), KEYCLOAK_URL, REALM,
// KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD (setup creates and teardown deletes a client and the users), VUS, DURATION
// (time at full load), FLEET (fridges the users read, default 50, SHORT 10), SHORT.
//
// The limits: p95 < 1.5 s, below the gateway's own cut at 2 s (RNF-05, a call over it is answered 503 and counted as an
// error, and the p95 is read from the answers that did arrive, so a limit of 2 s would be met by a service whose answers all
// come just before the cut); the same limit as the stress script. Errors (anything but 200 or the bulkhead's 503) < 1 %; the bulkhead's 503 (load shedding, Retry-After 1) is not an error but is counted and may not
// exceed 5 % of the requests: more than that means the route is undersized for this load.
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const VUS = c.intEnv('VUS', c.SHORT ? 10 : 100);
const FLEET = c.intEnv('FLEET', c.SHORT ? 10 : 50);
const HOLD = c.durationEnv('DURATION', c.SHORT ? '30s' : '5m');
const RAMP = c.SHORT ? '10s' : '1m';
const P95_MS = 1500;   // below the gateway's own cut of 2 s: see the header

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
    [`http_req_duration{expected_response:true,gw:yes,api:readings}`]: [`p(95)<${P95_MS}`],
    coldchain_errors: ['rate<0.01'],
    coldchain_shed: ['rate<0.05'],
    coldchain_other_503: ['count==0'],            // a breaker or service 503 is an outage, not load shedding
    [REQS_KEY]: ['count>0'],                      // a run that sent nothing must not pass
    checks: ['rate>0.99'],
    token_refresh_failures: ['count==0'],         // a VU without a token stops sending: the load would not be applied
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return c.prepare(VUS, FLEET);
}

export default function (data) {
  c.iteration(data, {});
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'coldchain-load', {
    title: `ms-cold-chain dashboard load test, ${VUS} users`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'coldchain_errors',
    failedLabel: 'Errors (anything but 200 or a bulkhead 503)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'coldchain_shed' }],
    counters: [
      { label: '503 that is not the bulkhead (expected: 0)', metric: 'coldchain_other_503' },
      { label: '429 rate limited', metric: 'coldchain_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
