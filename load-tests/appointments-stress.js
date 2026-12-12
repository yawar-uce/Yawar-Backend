// k6 stress test of ms-appointments through the API Gateway: the same traffic as appointments-load.js, with the number
// of donors raised in stages until something breaks, and a report of where.
//
//   make load-appointments-stress                 50 -> 100 -> 200 -> 300 -> 400 donors, 30 s ramp + 90 s each
//   make load-appointments-stress SHORT=true      10 -> 20 -> 30 donors, 5 s ramp + 15 s each (smoke)
//   VUS=500 make load-appointments-stress         the highest stage (the earlier ones are 1/8, 1/4, 1/2, 3/4 of it)
//
// Every request carries the tag stage=sN, and a recorder threshold per stage (always true) makes k6 keep one
// sub-metric of p95 and errors per stage. The summary then names the first stage in which p95 reached the limit or
// more than 1 % of the requests failed: that stage is the breaking point. The limit is 2 s because the gateway cuts
// every call at 2 s (RNF-05) and answers 503, which counts as an error: above 2 s latency shows up as errors, and the
// p95 limit is what the answers that do arrive must keep. The global thresholds (p95 < 2 s,
// errors < 1 % over the whole run) fail the run (exit code 99) as soon as any stage broke them, so a stress run that
// finds the limit ends with FAILED thresholds; that is the finding, not a defect of the script. A run that stays
// green says the highest stage was held.
//
// Setup cost: one Keycloak user and one registered donor per virtual user of the highest stage (400 by default),
// roughly 2 to 3 minutes.
import * as y from './lib/yawar.js';
import { iteration, prepareMix } from './lib/mix.js';
import { outputs, metric, DURATION_KEY, FAILED_KEY, REQS_KEY } from './lib/report.js';

const TOP = y.intEnv('VUS', y.SHORT ? 30 : 400);
const LEVELS = (y.SHORT ? [1 / 3, 2 / 3, 1] : [1 / 8, 1 / 4, 1 / 2, 3 / 4, 1]).map((f) => Math.max(1, Math.round(TOP * f)));
const RAMP_S = y.SHORT ? 5 : 30;
const HOLD_S = y.SHORT ? 15 : y.intEnv('STAGE_SECONDS', 90);
const STAGE_S = RAMP_S + HOLD_S;
const P95_LIMIT_MS = 2000;   // the gateway's own cut: see the header
const ERROR_LIMIT = 0.01;

const stageName = (i) => `s${i + 1}`;
const durationKey = (i) => `http_req_duration{expected_response:true,gw:yes,stage:${stageName(i)}}`;
const failedKey = (i) => `http_req_failed{gw:yes,stage:${stageName(i)}}`;

const recorders = {};
LEVELS.forEach((_, i) => {
  recorders[durationKey(i)] = ['max>=0'];     // never fails: only makes k6 keep the sub-metric
  recorders[failedKey(i)] = ['rate>=0'];
});

export const options = {
  scenarios: {
    stress: {
      executor: 'ramping-vus', startVUs: 0, gracefulRampDown: '10s',
      stages: LEVELS.flatMap((target) => [{ duration: `${RAMP_S}s`, target }, { duration: `${HOLD_S}s`, target }])
        .concat([{ duration: '10s', target: 0 }]),
    },
  },
  setupTimeout: '20m',
  teardownTimeout: '5m',
  thresholds: Object.assign({
    [DURATION_KEY]: [`p(95)<${P95_LIMIT_MS}`],
    [FAILED_KEY]: [`rate<${ERROR_LIMIT}`],
    [REQS_KEY]: ['count>0'],
    token_refresh_failures: ['count==0'],
  }, recorders),
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return prepareMix(TOP);   // startedAt is taken at the end of setup, just before the first stage begins
}

export default function (data) {
  const elapsedS = (Date.now() - data.startedAt) / 1000;
  const i = Math.min(LEVELS.length - 1, Math.max(0, Math.floor(elapsedS / STAGE_S)));
  iteration(data, { stage: stageName(i) });
}

export function teardown(data) {
  y.finish(data);
}

function stageTable(data) {
  const rows = ['| Stage | Donors (target) | Requests | p95 | Unexpected responses | Verdict |', '|---|---|---|---|---|---|'];
  let broke = null;
  LEVELS.forEach((level, i) => {
    const d = metric(data, durationKey(i));
    const f = metric(data, failedKey(i));
    if (!d || !f) {
      rows.push(`| ${stageName(i)} | ${level} | 0 | n/a | n/a | not reached |`);
      return;
    }
    const p95 = d['p(95)'];
    const bad = p95 >= P95_LIMIT_MS || f.rate >= ERROR_LIMIT;
    if (bad && broke === null) broke = i;
    rows.push(`| ${stageName(i)} | ${level} | ${f.passes + f.fails} | ${p95.toFixed(0)} ms | ${(f.rate * 100).toFixed(2)} % | ${bad ? '**BROKEN**' : 'held'} |`);
  });
  const verdict = broke === null
    ? `No stage broke the limits (p95 < ${P95_LIMIT_MS} ms, errors < ${ERROR_LIMIT * 100} %): ${LEVELS[LEVELS.length - 1]} donors held.`
    : `Breaking point: stage ${stageName(broke)} (${LEVELS[broke]} donors): p95 reached ${P95_LIMIT_MS} ms or more than ${ERROR_LIMIT * 100} % of the requests failed.`;
  return ['#### Stages', '', ...rows, '', verdict];
}

export function handleSummary(data) {
  return outputs(data, 'appointments-stress', {
    title: `ms-appointments stress test, up to ${TOP} donors`,
    profile: y.SHORT ? 'short' : 'full',
    counters: [
      { label: 'Bookings made (and cancelled)', metric: 'appointments_booked' },
      { label: '429 rate limited', metric: 'appointments_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
    extra: stageTable(data),
    hiddenThresholds: 'stage:s\\d+',
  });
}
