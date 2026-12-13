// k6 spike test of ms-appointments through the API Gateway: a quiet baseline, a sudden jump to many donors, and the
// same baseline again to see whether the system recovers (circuit breaker of the gateway closed, no queue left behind).
//
//   make load-appointments-spike                 20 donors, jump to 300 in 10 s for 2 min, back to 20 for 2 min
//   make load-appointments-spike SHORT=true      5 donors, jump to 40 for 20 s, back to 5 for 20 s (smoke)
//   VUS=500 make load-appointments-spike         the height of the spike
//
// Requests carry the tag phase=baseline|spike|recovery. Thresholds: during the spike p95 < 2 s and errors < 5 % (it may
// degrade, not collapse); before and after it p95 < 2 s and errors < 1 %, so a recovery that does not happen fails the
// run. 2 s is the gateway's own cut (RNF-05): it answers 503 to any call that takes longer, and that 503 counts as an
// error, so above 2 s latency is enforced by the error rate; the p95 limit is what the answers that do arrive must keep.
// Same traffic as appointments-load.js (lib/mix.js).
//
// Setup cost: one registered donor per virtual user of the spike (300 by default), roughly 2 minutes.
import * as y from './lib/yawar.js';
import { iteration, prepareMix } from './lib/mix.js';
import { outputs, DURATION_KEY, FAILED_KEY, REQS_KEY } from './lib/report.js';

const PEAK = y.intEnv('VUS', y.SHORT ? 40 : 300);
const BASE = y.SHORT ? 5 : Math.min(20, PEAK);
const S = y.SHORT
  ? { baseline: 15, jump: 5, spike: 20, drop: 5, recovery: 20 }
  : { baseline: 60, jump: 10, spike: 120, drop: 10, recovery: 120 };

// Seconds from the start of the scenario to the end of each phase (the jump belongs to the spike, the drop to the recovery).
const BASELINE_END = S.baseline;
const SPIKE_END = S.baseline + S.jump + S.spike;

const key = (metricName, phase) => `${metricName}{expected_response:true,gw:yes,phase:${phase}}`;
const failedKey = (phase) => `http_req_failed{gw:yes,phase:${phase}}`;

export const options = {
  scenarios: {
    spike: {
      executor: 'ramping-vus', startVUs: BASE, gracefulRampDown: '10s',
      stages: [
        { duration: `${S.baseline}s`, target: BASE },
        { duration: `${S.jump}s`, target: PEAK },
        { duration: `${S.spike}s`, target: PEAK },
        { duration: `${S.drop}s`, target: BASE },
        { duration: `${S.recovery}s`, target: BASE },
      ],
    },
  },
  setupTimeout: '20m',
  teardownTimeout: '5m',
  thresholds: {
    [key('http_req_duration', 'baseline')]: ['p(95)<2000'],
    [failedKey('baseline')]: ['rate<0.01'],
    [key('http_req_duration', 'spike')]: ['p(95)<2000'],
    [failedKey('spike')]: ['rate<0.05'],
    [key('http_req_duration', 'recovery')]: ['p(95)<2000'],
    [failedKey('recovery')]: ['rate<0.01'],
    // Whole run, for the report; looser than the phases, which are what decides.
    [DURATION_KEY]: ['p(95)<2000'],
    [FAILED_KEY]: ['rate<0.05'],
    [REQS_KEY]: ['count>0'],
    token_refresh_failures: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return prepareMix(PEAK);
}

export default function (data) {
  const elapsedS = (Date.now() - data.startedAt) / 1000;
  const phase = elapsedS < BASELINE_END ? 'baseline' : elapsedS < SPIKE_END ? 'spike' : 'recovery';
  iteration(data, { phase });
}

export function teardown(data) {
  y.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'appointments-spike', {
    title: `ms-appointments spike test, ${BASE} -> ${PEAK} donors`,
    profile: y.SHORT ? 'short' : 'full',
    counters: [
      { label: 'Bookings made (and cancelled)', metric: 'appointments_booked' },
      { label: '429 rate limited', metric: 'appointments_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
  });
}
