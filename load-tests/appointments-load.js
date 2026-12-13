// k6 load test of ms-appointments through the API Gateway (V-05, RNF-05): 100 donors list points and slots and book and
// cancel places for 5 minutes. See lib/mix.js for the traffic and lib/yawar.js for the test data and its cost.
//
//   make load-appointments                     100 VUs, 1 min ramp + 5 min, p95 <= 2 s, errors < 1 %
//   make load-appointments SHORT=true          10 VUs, 10 s ramp + 30 s (smoke for CI and local runs), p95 < 2 s
//   VUS=50 DURATION=2m make load-appointments  other size
//
// Environment: BASE_URL (the gateway, default http://localhost:8000; GATEWAY_URL also works), KEYCLOAK_URL, REALM,
// KEYCLOAK_ADMIN_USER / KEYCLOAK_ADMIN_PASSWORD (setup creates and teardown deletes a client and the users), VUS,
// DURATION (time at full load), SHORT.
import * as y from './lib/yawar.js';
import { iteration, prepareMix } from './lib/mix.js';
import { outputs, DURATION_KEY, FAILED_KEY, REQS_KEY } from './lib/report.js';

const VUS = y.intEnv('VUS', y.SHORT ? 10 : 100);
const HOLD = y.durationEnv('DURATION', y.SHORT ? '30s' : '5m');
const RAMP = y.SHORT ? '10s' : '1m';
const P95_MS = 2000;   // the gateway cuts every call at 2 s (RNF-05); a slower call is a 504, counted as an error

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
    [`http_req_duration{expected_response:true,gw:yes,api:book}`]: [`p(95)<${P95_MS}`],
    [FAILED_KEY]: ['rate<0.01'],
    [REQS_KEY]: ['count>0'],                    // a run that sent nothing must not pass
    checks: ['rate>0.99'],
    token_refresh_failures: ['count==0'],       // a VU without a token stops sending: the load would not be applied
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return prepareMix(VUS);
}

export default function (data) {
  iteration(data, {});
}

export function teardown(data) {
  y.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'appointments-load', {
    title: `ms-appointments load test, ${VUS} donors`,
    profile: y.SHORT ? 'short' : 'full',
    counters: [
      { label: 'Bookings made (and cancelled)', metric: 'appointments_booked' },
      { label: '429 rate limited', metric: 'appointments_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
