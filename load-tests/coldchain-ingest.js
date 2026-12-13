// The ingestion test of ms-cold-chain: simulated sensors publish over MQTT, the pipeline (Mosquitto, ms-cold-chain, Kafka,
// TimescaleDB) stores the readings, and this script proves that every reading that the broker acknowledged is stored exactly
// once and measures how many are stored per second. k6 has no MQTT in core, so the readings are published by the
// `coldchain-simulator` container, driven by load-tests/coldchain.sh (`make load-coldchain-ingest`): see the README for why
// that is preferred to an xk6 extension. The script itself has two phases, chosen with PHASE:
//
//   PHASE=prepare  registers the fleet (FLEET fridges, fixed labels, idempotent: the same fridges on every run) and writes
//                  results/coldchain-fleet.json and results/coldchain-fleet.ids (the ids the simulator publishes for).
//   PHASE=verify   after the simulator stages. Environment INGEST_STAGES is a JSON array written by coldchain.sh, one object per
//                  simulator run: { name, rate (readings/s per fridge), fridges, from, to (ISO instants around the run),
//                  published, silent, failed } where `published` is what the simulator counted after the broker's QoS 1 ack.
//                  It waits (up to DRAIN_S) until the stored readings of the fleet reach the published ones, then compares,
//                  per stage and overall, the readings stored in [from, to) with the readings published in that stage. While it
//                  waits it samples the stored count against the wall clock: if the pipeline was behind, the growth between the
//                  samples is the rate at which it drains, that is, its sustained rate (see the README, "Ingestion").
//
// "Exactly once": the simulator's timestamps are unique per fridge (a tick of a virtual clock, microsecond precision) and
// the table's key is (sensor, ts), so published unique readings = stored readings must hold with no gap and no excess.
// Fewer stored is a lost reading; more stored means somebody else published for the same fridges. Either fails the run.
// The count comes through the API (GET /api/v1/fridges/{id}/readings, `total`, one fridge at a time), the same path a user
// sees; the SQL equivalent is in the README.
//
// Gateway limits: 60 requests a minute per user, so the fleet is read by one user per 5 fridges.
import http from 'k6/http';
import { sleep } from 'k6';
import { Gauge } from 'k6/metrics';
import * as c from './lib/coldchain.js';

const PHASE = __ENV.PHASE || 'verify';
const FLEET = c.intEnv('FLEET', c.SHORT ? 10 : 50);
const DRAIN_S = c.intEnv('DRAIN_S', c.SHORT ? 60 : 120);
const POLL_S = 10;
const STALL_S = 30;   // nothing new stored for this long: the backlog is over, what is missing is lost, not late
const PER_USER = 5;

const STAGES = PHASE === 'verify' ? JSON.parse(__ENV.INGEST_STAGES || '[]') : [];
const FLEET_FILE = PHASE === 'verify' ? JSON.parse(open('results/coldchain-fleet.json')) : null;

const published = new Gauge('ingest_published');
const stored = new Gauge('ingest_stored');
const diff = new Gauge('ingest_diff');                    // stored - published: 0 is the only good value
const drainSeconds = new Gauge('ingest_drain_seconds');   // from the first sample until the last reading arrived
const drainRate = new Gauge('ingest_drain_rate');         // readings stored per wall-clock second while the backlog drained
const stageGauges = STAGES.map((_, i) => ({
  published: new Gauge(`ingest_s${i + 1}_published`),
  stored: new Gauge(`ingest_s${i + 1}_stored`),
  diff: new Gauge(`ingest_s${i + 1}_diff`),
  failedRate: new Gauge(`ingest_s${i + 1}_failed_rate`),   // publishes the simulator could not make / all it tried
}));

// What the pipeline must hold. A stage whose nominal rate (fridges x readings/s) is at most GATE_RATE must store every
// reading. Set it at or below the sustained rate of one ms-cold-chain replica measured in the README (the rate at which the
// ingestor takes a reading from the broker, publishes it to Kafka and waits for the ack, one at a time): up to there the
// broker's queue for the ingestor never grows, so the stage is lossless whatever its length. Above it the queue grows at
// (rate - sustained) readings/s and the broker drops what does not fit in it (20000), after buffer / (rate - sustained)
// seconds: such a stage is a stress stage, its loss is the reported breaking point (readings the sensor was already told
// were delivered) and does not fail the run. More readings stored than published always fails: nobody else may publish for
// these fridges. GATE_RATE=0 gates nothing. The design load is 50 fridges every 5 s (10 readings/s, an assumption: the
// documents give none).
const GATE_RATE = c.intEnv('INGEST_GATE', 250);
const nominal = (s) => s.rate * s.fridges;
const gated = (s) => nominal(s) <= GATE_RATE;

const thresholds = {};
if (PHASE === 'verify') {            // the prepare phase emits none of these metrics
  thresholds.ingest_published = ['value>0'];      // a run that published nothing must not pass
  thresholds.ingest_diff = ['value<=0'];          // never more stored than published
  STAGES.forEach((s, i) => {
    thresholds[`ingest_s${i + 1}_diff`] = [gated(s) ? 'value==0' : 'value<=0'];
    // A stage that published nothing proves nothing (a "stored == published == 0" would pass), and in a gated stage the
    // simulator may fail to publish at most one reading in two hundred (measured on 2026-12-11: 0.006 % at 100/s, 0.3 % at
    // 250/s, 1.0 % at 500/s: the simulator's own MQTT window, not the pipeline; a failed publish is never acknowledged, so
    // it is not a loss). Above the gate the rate is reported, not gated.
    thresholds[`ingest_s${i + 1}_published`] = ['value>0'];
    if (gated(s)) thresholds[`ingest_s${i + 1}_failed_rate`] = ['value<=0.005'];
  });
}

export const options = {
  vus: 1, iterations: 1,
  setupTimeout: '10m',
  teardownTimeout: '5m',
  thresholds,
  summaryTrendStats: ['avg', 'min', 'med', 'max', 'p(90)', 'p(95)', 'p(99)'],
};

export function setup() {
  if (PHASE === 'prepare') return c.prepare(Math.ceil(FLEET / 40), FLEET);
  if (PHASE !== 'verify') throw new Error(`PHASE must be prepare or verify, not '${PHASE}'`);
  if (STAGES.length === 0) throw new Error('INGEST_STAGES is empty: coldchain.sh writes it after the simulator runs');
  return c.prepare(Math.ceil(FLEET_FILE.ids.length / PER_USER), FLEET_FILE.ids.length);
}

/** The readings stored in [from, to) over the whole fleet, read in batches with every user taking its share of the fridges. */
function storedIn(data, from, to) {
  const ids = FLEET_FILE.ids;
  let sum = 0;
  for (let at = 0; at < ids.length; at += 6) {
    const chunk = ids.slice(at, at + 6);
    const requests = chunk.map((id, k) => ['GET',
      `${c.BASE_URL}/api/v1/fridges/${id}/readings?from=${encodeURIComponent(from)}&to=${encodeURIComponent(to)}&size=1`, null,
      { headers: c.bearer(data.sessions[Math.floor((at + k) / PER_USER) % data.sessions.length].access), tags: { api: 'verify' } }]);
    http.batch(requests).forEach((res, k) => {
      if (res.status !== 200) throw new Error(`Counting the readings of fridge ${chunk[k]} answered ${res.status} ${res.body}`);
      sum += res.json('total');
    });
  }
  return sum;
}

export default function (data) {
  if (PHASE !== 'verify') return;
  const first = STAGES[0].from;
  const last = STAGES[STAGES.length - 1].to;
  const total = STAGES.reduce((n, s) => n + s.published, 0);
  const waitStart = Date.now();
  const deadline = waitStart + DRAIN_S * 1000;
  let count = storedIn(data, first, last);
  let lastChange = waitStart;      // the last moment the count grew
  const samples = [{ t: Date.now(), n: count }];   // wall clock, taken when each count was read
  while (count < total && Date.now() < deadline && Date.now() - lastChange < STALL_S * 1000) {
    sleep(POLL_S);
    const next = storedIn(data, first, last);
    if (next !== count) lastChange = Date.now();
    count = next;
    samples.push({ t: Date.now(), n: count });
  }
  published.add(total);
  stored.add(count);
  diff.add(count - total);
  drainSeconds.add((lastChange - waitStart) / 1000);
  // The rate at which the stored count grew, in wall-clock seconds, between the first sample and the last one that still
  // grew. Only when there was a backlog to drain does this say something: a backlog drains at the pipeline's own speed.
  // It is not "readings in the window of the stage divided by the length of the window", which is the rate the simulator
  // published at whatever the pipeline did, because the readings are counted by the time the sensor measured them.
  const grown = samples.filter((x, k) => k === 0 || x.n > samples[k - 1].n);
  if (grown.length >= 2) {
    const a = grown[0];
    const b = grown[grown.length - 1];
    if (b.t > a.t) drainRate.add((b.n - a.n) / ((b.t - a.t) / 1000));
  }
  STAGES.forEach((s, i) => {
    const n = storedIn(data, s.from, s.to);
    stageGauges[i].published.add(s.published);
    stageGauges[i].stored.add(n);
    stageGauges[i].diff.add(n - s.published);
    stageGauges[i].failedRate.add(s.failed / Math.max(1, s.published + s.failed));
  });
}

export function teardown(data) {
  c.finish(data);
}

const value = (data, name) => {
  const m = data.metrics[name];
  if (!m) return null;
  return (m.values || m).value;
};

function report(data) {
  const out = ['### ms-cold-chain ingestion test (k6 verify, simulator-driven)', ''];
  out.push('| Stage | Rate per fridge | Fridges | Nominal readings/s | Window | Published (acked by the broker) | Failed publishes | Stored | Stored - published | Verdict |');
  out.push('|---|---|---|---|---|---|---|---|---|---|');
  let breaking = null;
  let failed = false;
  STAGES.forEach((s, i) => {
    const windowS = (Date.parse(s.to) - Date.parse(s.from)) / 1000;
    const n = value(data, `ingest_s${i + 1}_stored`);
    const d = value(data, `ingest_s${i + 1}_diff`);
    let verdict = 'n/a (not counted)';
    if (d !== null) {
      if (d > 0) { verdict = '**EXCESS** (somebody else published for these fridges)'; failed = true; }
      else if (d < 0 && gated(s)) { verdict = '**LOSS, FAILED** (within the gated rate)'; failed = true; }
      else if (d < 0) { verdict = 'LOSS (stress stage, reported)'; if (breaking === null) breaking = i; }
      else verdict = 'all stored once';
    }
    out.push(`| ${s.name} | ${s.rate}/s | ${s.fridges} | ${nominal(s)} | ${windowS.toFixed(0)} s | ${s.published} | ${s.failed} | ${n === null ? 'n/a' : n} | ${d === null ? 'n/a' : d} | ${verdict} |`);
  });
  const total = value(data, 'ingest_published');
  const count = value(data, 'ingest_stored');
  const d = value(data, 'ingest_diff');
  out.push('');
  out.push('| Metric | Value |');
  out.push('|---|---|');
  out.push(`| Published (all stages) | ${total === null ? 'n/a' : total} |`);
  out.push(`| Stored in the same windows | ${count === null ? 'n/a' : count} |`);
  // No count after the run (default() threw before it took it): there is nothing to compare, and "OK" would be a lie.
  const integrity = d === null || count === null ? '**FAILED** (the stored count was not taken: the verification did not finish)'
    : d === 0 ? 'OK, every published reading stored exactly once'
    : failed ? `**FAILED** (stored - published = ${d})`
      : `OK up to ${GATE_RATE} readings/s; loss above it (stored - published = ${d})`;
  out.push(`| Integrity | ${integrity} |`);
  if (breaking !== null) {
    out.push(`| Breaking point | stage ${STAGES[breaking].name}, ${nominal(STAGES[breaking])} readings/s nominal: stored ${value(data, `ingest_s${breaking + 1}_stored`)} of ${STAGES[breaking].published} |`);
  }
  const drain = value(data, 'ingest_drain_seconds');
  out.push(`| Wall-clock seconds from the first count (right after the last stage) until the last reading arrived (waits at most ${DRAIN_S} s, stops when nothing arrives for ${STALL_S} s) | ${drain === null ? 'n/a' : `${drain.toFixed(0)} s`} |`);
  const rate = value(data, 'ingest_drain_rate');
  out.push(`| Sustained rate: readings stored per wall-clock second while the backlog drained after the last stage | ${rate === null ? 'n/a (nothing was left to drain: the pipeline had kept up)' : `${rate.toFixed(0)}/s`} |`);
  out.push(`| Simulator: not published (silent / failed) | ${STAGES.reduce((n, s) => n + s.silent, 0)} / ${STAGES.reduce((n, s) => n + s.failed, 0)} |`);
  out.push('');
  out.push('| Threshold | Metric | Result |');
  out.push('|---|---|---|');
  for (const name of Object.keys(data.metrics)) {
    const m = data.metrics[name];
    for (const expr of Object.keys(m.thresholds || {})) {
      const t = m.thresholds[expr];
      const ok = typeof t === 'object' ? t.ok : !!t;
      out.push(`| \`${expr}\` | \`${name}\` | ${ok ? 'passed' : '**FAILED**'} |`);
    }
  }
  out.push('');
  return out.join('\n');
}

export function handleSummary(data) {
  if (PHASE === 'prepare') {
    const fleet = (data.setup_data && data.setup_data.fleet) || [];
    return {
      'results/coldchain-fleet.json': JSON.stringify({ ids: fleet.map((f) => f.id), labels: fleet.map((f) => f.label) }),
      'results/coldchain-fleet.ids': `${fleet.map((f) => f.id).join(',')}\n`,
      stdout: `Fleet of ${fleet.length} fridge(s) ready (${c.FLEET_PREFIX}*)\n`,
    };
  }
  delete data.setup_data;   // holds tokens
  const md = report(data);
  return {
    'results/coldchain-ingest.json': JSON.stringify(data, null, 2),
    'results/coldchain-ingest.md': md,
    stdout: `${md.replace(/^### /gm, '').replace(/\*\*/g, '').replace(/`/g, '')}\n`,
  };
}
