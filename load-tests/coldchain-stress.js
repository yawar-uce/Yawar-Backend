// k6 stress test of the ms-cold-chain dashboard API through the API Gateway: the traffic of coldchain-load.js with the number
// of users raised in stages until something breaks, and a report of where.
//
//   make load-coldchain-stress                 50 -> 100 -> 200 -> 300 -> 400 users, 30 s ramp + 90 s each
//   make load-coldchain-stress SHORT=true      10 -> 20 -> 30 users, 5 s ramp + 15 s each (smoke)
//   VUS=500 make load-coldchain-stress         the highest stage (the earlier ones are 1/8, 1/4, 1/2, 3/4 of it)
//
// Every request carries the tag stage=sN and a recorder threshold per stage (always true) makes k6 keep one sub-metric of
// p95, errors and shed per stage. The summary names the first stage in which p95 reached 1.5 s, more than 1 % of the
// requests were errors or more than 5 % were shed by the bulkhead: that stage is the breaking point. 1.5 s is below the
// gateway's own cut of 2 s (RNF-05): the limit is crossed before the gateway starts answering 503 on its own. The global
// thresholds (the same limits over the whole run) fail the run (exit code 99) as soon as any stage broke them, so a stress
// run that finds the limit ends with FAILED thresholds; that is the finding, not a defect of the script. A run that stays
// green says the highest stage was held.
//
// Setup cost: one Keycloak user per virtual user of the highest stage (400 by default), roughly 2 to 3 minutes.
import * as c from './lib/coldchain.js';
import { outputs, metric, DURATION_KEY, REQS_KEY } from './lib/report.js';

const TOP = c.intEnv('VUS', c.SHORT ? 30 : 400);
const FLEET = c.intEnv('FLEET', c.SHORT ? 10 : 50);
const LEVELS = (c.SHORT ? [1 / 3, 2 / 3, 1] : [1 / 8, 1 / 4, 1 / 2, 3 / 4, 1]).map((f) => Math.max(1, Math.round(TOP * f)));
const RAMP_S = c.SHORT ? 5 : 30;
const HOLD_S = c.SHORT ? 15 : c.intEnv('STAGE_SECONDS', 90);
const STAGE_S = RAMP_S + HOLD_S;
const P95_LIMIT_MS = 1500;   // below the gateway's own cut of 2 s: see the header
const ERROR_LIMIT = 0.01;
const SHED_LIMIT = 0.05;

const stageName = (i) => `s${i + 1}`;
const durationKey = (i) => `http_req_duration{expected_response:true,gw:yes,stage:${stageName(i)}}`;
const errorKey = (i) => `coldchain_errors{stage:${stageName(i)}}`;
const shedKey = (i) => `coldchain_shed{stage:${stageName(i)}}`;

const recorders = {};
LEVELS.forEach((_, i) => {
  recorders[durationKey(i)] = ['max>=0'];     // never fails: only makes k6 keep the sub-metric
  recorders[errorKey(i)] = ['rate>=0'];
  recorders[shedKey(i)] = ['rate>=0'];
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
    coldchain_errors: [`rate<${ERROR_LIMIT}`],
    coldchain_shed: [`rate<${SHED_LIMIT}`],
    coldchain_other_503: ['count==0'],
    [REQS_KEY]: ['count>0'],
    token_refresh_failures: ['count==0'],
  }, recorders),
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  return c.prepare(TOP, FLEET);   // startedAt is taken at the end of setup, just before the first stage begins
}

export default function (data) {
  const elapsedS = (Date.now() - data.startedAt) / 1000;
  const i = Math.min(LEVELS.length - 1, Math.max(0, Math.floor(elapsedS / STAGE_S)));
  c.iteration(data, { stage: stageName(i) });
}

export function teardown(data) {
  c.finish(data);
}

function stageTable(data) {
  const rows = ['| Stage | Users (target) | Requests | p95 | Errors | Shed | Verdict |', '|---|---|---|---|---|---|---|'];
  let broke = null;
  LEVELS.forEach((level, i) => {
    const d = metric(data, durationKey(i));
    const e = metric(data, errorKey(i));
    const s = metric(data, shedKey(i));
    if (!d || !e || !s) {
      rows.push(`| ${stageName(i)} | ${level} | 0 | n/a | n/a | n/a | not reached |`);
      return;
    }
    const p95 = d['p(95)'];
    const bad = p95 >= P95_LIMIT_MS || e.rate >= ERROR_LIMIT || s.rate >= SHED_LIMIT;
    if (bad && broke === null) broke = i;
    rows.push(`| ${stageName(i)} | ${level} | ${e.passes + e.fails} | ${p95.toFixed(0)} ms | ${(e.rate * 100).toFixed(2)} % | ${(s.rate * 100).toFixed(2)} % | ${bad ? '**BROKEN**' : 'held'} |`);
  });
  const verdict = broke === null
    ? `No stage broke the limits (p95 < ${P95_LIMIT_MS} ms, errors < ${ERROR_LIMIT * 100} %, shed < ${SHED_LIMIT * 100} %): ${LEVELS[LEVELS.length - 1]} users held.`
    : `Breaking point: stage ${stageName(broke)} (${LEVELS[broke]} users): p95 reached ${P95_LIMIT_MS} ms, or more than ${ERROR_LIMIT * 100} % of the requests were errors, or more than ${SHED_LIMIT * 100} % were shed by the bulkhead.`;
  return ['#### Stages', '', ...rows, '', verdict];
}

export function handleSummary(data) {
  return outputs(data, 'coldchain-stress', {
    title: `ms-cold-chain dashboard stress test, up to ${TOP} users`,
    profile: c.SHORT ? 'short' : 'full',
    failedMetric: 'coldchain_errors',
    failedLabel: 'Errors (anything but 200 or a bulkhead 503)',
    rates: [{ label: 'Shed by the gateway bulkhead (503 + Retry-After)', metric: 'coldchain_shed' }],
    counters: [
      { label: '503 that is not the bulkhead (expected: 0)', metric: 'coldchain_other_503' },
      { label: '429 rate limited', metric: 'coldchain_rate_limited' },
      { label: 'Token refresh failures', metric: 'token_refresh_failures' },
    ],
    extra: stageTable(data),
    hiddenThresholds: 'stage:s\\d+',
  });
}
