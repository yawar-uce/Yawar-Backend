// k6 spike test of the ms-cold-chain dashboard API through the API Gateway: a quiet baseline, a sudden jump to many users
// (a shift change, an alert that sends everyone to the dashboard) and the same baseline again to see whether the system
// recovers (circuit breaker of the gateway closed, no queue left behind).
//
//   make load-coldchain-spike                 20 users, jump to 300 in 10 s for 2 min, back to 20 for 2 min
//   make load-coldchain-spike SHORT=true      5 users, jump to 40 for 20 s, back to 5 for 20 s (smoke)
//   VUS=500 make load-coldchain-spike         the height of the spike
//
// Requests carry the tag phase=baseline|spike|recovery. Thresholds: during the spike p95 < 2 s and errors < 5 % (it may
// degrade, not collapse); before and after it p95 < 2 s and errors < 1 % and no shed answers beyond 1 %, so a recovery that
// does not happen fails the run. 2 s is the gateway's own cut (RNF-05). The bulkhead's 503 during the spike is shed load,
// not an error: it is counted per phase and reported. Traffic: lib/coldchain.js.
//
// Setup cost: one Keycloak user per virtual user of the spike (300 by default), roughly 2 minutes.
import * as c from './lib/coldchain.js';
import { outputs, DURATION_KEY, REQS_KEY } from './lib/report.js';

const PEAK = c.intEnv('VUS', c.SHORT ? 40 : 300);
const BASE = c.SHORT ? 5 : Math.min(20, PEAK);
const FLEET = c.intEnv('FLEET', c.SHORT ? 10 : 50);
const S = c.SHORT
  ? { baseline: 15, jump: 5, spike: 20, drop: 5, recovery: 20 }
  : { baseline: 60, jump: 10, spike: 120, drop: 10, recovery: 120 };

// Seconds from the start of the scenario to the end of each phase (the jump belongs to the spike, the drop to the recovery).
const BASELINE_END = S.baseline;
const SPIKE_END = S.baseline + S.jump + S.spike;

const durationKey = (phase) => `http_req_duration{expected_response:true,gw:yes,phase:${phase}}`;
const errorKey = (phase) => `coldchain_errors{phase:${phase}}`;
const shedKey = (phase) => `coldchain_shed{phase:${phase}}`;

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
    [durationKey('baseline')]: ['p(95)<2000'],
    [errorKey('baseline')]: ['rate<0.01'],
    [shedKey('baseline')]: ['rate<0.01'],
    [durationKey('spike')]: ['p(95)<2000'],
    [errorKey('spike')]: ['rate<0.05'],
    [shedKey('spike')]: ['rate>=0'],                 // reported, not gated: shedding is what the bulkhead is for
    [durationKey('recovery')]: ['p(95)<2000'],
    [errorKey('recovery')]: ['rate<0.01'],
    [shedKey('recovery')]: ['rate<0.01'],
    // Whole run, for the report; looser than the phases, which are what decides.
    [DURATION_KEY]: ['p(95)<2000'],
    coldchain_errors: ['rate<0.05'],
    coldchain_other_503: ['count==0'],
    [REQS_KEY]: ['count>0'],
    token_refresh_failures: ['count==0'],
  },
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return c.prepare(PEAK, FLEET);
}

export default function (data) {
  const elapsedS = (Date.now() - data.startedAt) / 1000;
  const phase = elapsedS < BASELINE_END ? 'baseline' : elapsedS < SPIKE_END ? 'spike' : 'recovery';
  c.iteration(data, { phase });
}

export function teardown(data) {
  c.finish(data);
}

export function handleSummary(data) {
  return outputs(data, 'coldchain-spike', {
    title: `ms-cold-chain dashboard spike test, ${BASE} -> ${PEAK} users`,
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
