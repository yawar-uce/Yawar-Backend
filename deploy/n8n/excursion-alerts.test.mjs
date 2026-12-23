// Tests of the cold-chain alert workflow (YAW-243): `node --test deploy/n8n/*.test.mjs`. The Code nodes are run exactly as they are
// stored in excursion-alerts.json, with a stand-in for the few n8n globals they use.
import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { dirname, join } from 'node:path';
import test from 'node:test';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const read = (file) => readFileSync(join(here, file), 'utf8');
const workflow = JSON.parse(read('excursion-alerts.json'));
const node = (name) => workflow.nodes.find((n) => n.name === name);

/** A workflow run: the static data persists between the runs of one instance, like n8n's own. */
function instance() {
  const staticData = {};
  const outputs = {};
  const run = (name, items) => {
    const AsyncFunction = Object.getPrototypeOf(async () => {}).constructor;
    const fn = new AsyncFunction('$input', '$getWorkflowStaticData', '$', node(name).parameters.jsCode);
    const input = { all: () => items };
    const lookup = (other) => ({ all: () => outputs[other] });
    return fn(input, () => staticData, lookup).then((result) => {
      outputs[name] = result;
      return result;
    });
  };
  /** The whole path of an event up to the channel; `sent` says whether the channel confirmed it. */
  const deliver = async (event, sent = true) => {
    const kept = await run('Deduplicate', [{ json: event }]);
    if (kept.length === 0) return [];
    const formatted = await run('Format alert', kept);
    if (sent) await run('Mark alerted', formatted);
    return formatted;
  };
  return { staticData, run, deliver };
}

const now = () => new Date().toISOString();
const ago = (ms) => new Date(Date.now() - ms).toISOString();
const MIN = 60_000;
const HOUR = 60 * MIN;

const started = (excursionId = 'e1', extra = {}) => ({
  eventId: `s-${excursionId}`, eventType: 'coldchain.excursion.started', occurredAt: '2026-12-11T10:00:00Z',
  payload: { excursionId, fridgeId: 'f1', label: 'Red cells 1', locationId: 'l1', startedAt: '2026-12-11T10:00:00Z',
    temperature: 8.4, rangeMin: 2, rangeMax: 6, detectedAt: '2026-12-11T10:00:05Z', detectedLate: false, ...extra },
});
const closed = (excursionId = 'e1', extra = {}) => ({
  eventId: `c-${excursionId}`, eventType: 'coldchain.excursion.closed', occurredAt: '2026-12-11T10:05:00Z',
  payload: { excursionId, fridgeId: 'f1', label: 'Red cells 1', locationId: 'l1', startedAt: '2026-12-11T10:00:00Z',
    endedAt: '2026-12-11T10:05:10Z', durationSeconds: 310, exceededAllowedTime: true, minTemperature: 7,
    maxTemperature: 9, ...extra },
});
/** Recent, so that it is not history. */
const recentStarted = (id, extra = {}) => started(id, { startedAt: ago(2 * MIN), detectedAt: ago(2 * MIN - 5000), ...extra });
const recentClosed = (id, extra = {}) => closed(id, { startedAt: ago(10 * MIN), endedAt: ago(MIN), ...extra });

test('the first event of an excursion is alerted', async () => {
  const sent = await instance().deliver(recentStarted('e1'));
  assert.equal(sent.length, 1);
  assert.equal(sent[0].json.kind, 'started');
  assert.equal(sent[0].json.alertKey, 'e1:started');
});

test('the same excursion never alerts twice, however often the broker redelivers it', async () => {
  const n8n = instance();
  assert.equal((await n8n.deliver(recentStarted())).length, 1);
  for (let i = 0; i < 5; i += 1) assert.equal((await n8n.deliver(recentStarted())).length, 0);
  // Another event id for the same excursion (the outbox repeated it) is the same alert.
  assert.equal((await n8n.deliver({ ...recentStarted(), eventId: 'another' })).length, 0);
});

test('a duplicate inside one delivery is alerted once', async () => {
  const n8n = instance();
  const kept = await n8n.run('Deduplicate', [{ json: recentStarted() }, { json: recentStarted() }, { json: recentStarted('e2') }]);
  assert.deepEqual(kept.map((item) => item.json.alertKey), ['e1:started', 'e2:started']);
});

test('the resolved alert is sent once, after the excursion alert', async () => {
  const n8n = instance();
  assert.equal((await n8n.deliver(recentStarted())).length, 1);
  const resolved = await n8n.deliver(recentClosed('e1'));
  assert.equal(resolved.length, 1);
  assert.equal(resolved[0].json.kind, 'closed');
  assert.match(resolved[0].json.text, /^RESOLVED: /);
  assert.equal((await n8n.deliver(recentClosed('e1'))).length, 0);
  assert.equal((await n8n.deliver(recentStarted())).length, 0);
});

test('a closed event that arrives first is the only alert, worded as already resolved, and the start after it is dropped', async () => {
  const n8n = instance();
  const first = await n8n.deliver(recentClosed('e1'));
  assert.equal(first.length, 1);
  assert.match(first[0].json.subject, /already resolved/);
  assert.match(first[0].json.text, /^ALERT \(already resolved\): /);
  assert.ok(!first[0].json.text.startsWith('RESOLVED'));
  // The start that comes after must not page "ALERT" for a fridge that is fine again, and never twice.
  assert.equal((await n8n.deliver(recentStarted('e1'))).length, 0);
  assert.equal((await n8n.deliver(recentStarted('e1'))).length, 0);
  assert.equal((await n8n.deliver(recentClosed('e1'))).length, 0);
});

test('a closed event that arrives first while the start is still being retried: no RESOLVED then ALERT', async () => {
  const n8n = instance();
  // The start failed to be sent (nacked), the closed event overtook it, then the start comes back.
  assert.equal((await n8n.deliver(recentStarted('e1'), false)).length, 1);
  const closedFirst = await n8n.deliver(recentClosed('e1'));
  assert.equal(closedFirst.length, 1);
  const texts = [closedFirst[0].json.text, ...(await n8n.deliver(recentStarted('e1'))).map((i) => i.json.text)];
  const kinds = texts.map((text) => text.split(':')[0]);
  assert.ok(!(kinds.indexOf('RESOLVED') !== -1 && kinds.indexOf('ALERT') > kinds.indexOf('RESOLVED')), texts.join(' | '));
});

test('an alert that could not be sent is not lost: the message that comes back is alerted', async () => {
  const n8n = instance();
  assert.equal((await n8n.deliver(recentStarted(), false)).length, 1); // the channel failed, nothing was marked
  assert.equal((await n8n.deliver(recentStarted())).length, 1); // redelivered: alerted
  assert.equal((await n8n.deliver(recentStarted())).length, 0);
});

test('different excursions are different alerts', async () => {
  const n8n = instance();
  assert.equal((await n8n.deliver(recentStarted('e1'))).length, 1);
  assert.equal((await n8n.deliver(recentStarted('e2'))).length, 1);
});

test('messages that are not alerted excursion events are dropped', async () => {
  const n8n = instance();
  for (const event of [
    { eventType: 'donors.donor.registered', payload: { excursionId: 'x' } },
    // The quarantine event is for ms-inventory: this workflow does not page for it.
    { eventType: 'coldchain.excursion.detected', payload: { excursionId: 'x' } },
    { eventType: 'coldchain.excursion.started', payload: {} },
    { eventType: 'coldchain.excursion.started', payload: { excursionId: '' } },
    { eventType: 'coldchain.excursion.started' },
    {},
  ]) {
    assert.equal((await n8n.deliver(event)).length, 0);
  }
});

test('the alert says which fridge, how hot and since when, with no personal data', async () => {
  const [alert] = await instance().deliver(started());
  // started() is old (2026): it is a history-free fixture only because detectedLate is false.
  assert.equal(alert.json.subject, 'Yawar ALERT: Red cells 1 out of range');
  assert.equal(alert.json.text,
    'ALERT: fridge "Red cells 1" is out of range: 8.4 C (allowed 2 to 6 C) since 2026-12-11T10:00:00Z. Excursion e1.');
});

test('an alert for an excursion that was recorded late says so, and is not suppressed while it is recent', async () => {
  const [alert] = await instance().deliver(started('e1', {
    startedAt: ago(40 * MIN), detectedAt: ago(5 * MIN), detectedLate: true,
  }));
  assert.equal(alert.json.subject, 'Yawar LATE ALERT: Red cells 1 out of range');
  assert.match(alert.json.text, /^LATE ALERT: fridge "Red cells 1" is out of range: 8\.4 C/);
  assert.match(alert.json.text, /Recorded 35 min after it began: the readings reached the system late\./);
});

test('history is not paged: a late record of an excursion more than a day old is dropped, and so is its end', async () => {
  const n8n = instance();
  const lateAndOld = started('e1', { startedAt: ago(30 * HOUR), detectedAt: now(), detectedLate: true });
  assert.equal((await n8n.deliver(lateAndOld)).length, 0);
  assert.equal((await n8n.deliver(closed('e1', { startedAt: ago(30 * HOUR), endedAt: ago(29 * HOUR) }))).length, 0);
  // A fridge that has been out of range for more than a day and is reported on time is still paged.
  assert.equal((await n8n.deliver(started('e2', { startedAt: ago(30 * HOUR), detectedLate: false }))).length, 1);
});

test('the resolved alert says for how long', async () => {
  const n8n = instance();
  await n8n.deliver(recentStarted('e1'));
  const [alert] = await n8n.deliver(closed('e1', { startedAt: ago(2 * HOUR), endedAt: ago(HOUR) }));
  assert.equal(alert.json.subject, 'Yawar resolved: Red cells 1 back in range');
  assert.match(alert.json.text, /^RESOLVED: fridge "Red cells 1" is back in range after 5 min 10 s\./);
  assert.match(alert.json.text, /It was out of range from .+ to .+\. Excursion e1\.$/);
});

test('a very long label is cut', async () => {
  const [alert] = await instance().deliver(recentStarted('e1', { label: 'x'.repeat(500) }));
  assert.ok(alert.json.subject.length < 120);
});

test('what is remembered is bounded: a week and 5000 alerts', async () => {
  const n8n = instance();
  const week = 7 * 24 * 60 * 60 * 1000;
  n8n.staticData.alerted = { 'old:started': Date.now() - week - 1000, 'recent:started': Date.now() - 1000 };
  await n8n.deliver(recentStarted('fresh'));
  assert.deepEqual(Object.keys(n8n.staticData.alerted).sort(), ['fresh:started', 'recent:started']);

  const many = instance();
  many.staticData.alerted = Object.fromEntries(Array.from({ length: 5000 }, (_, i) => [`k${i}:started`, Date.now() - 100_000 + i]));
  many.staticData.alerted['keep:started'] = Date.now() - 10;
  await many.deliver(recentStarted('newest'));
  const keys = Object.keys(many.staticData.alerted);
  assert.equal(keys.length, 5000);
  assert.ok(keys.includes('newest:started') && keys.includes('keep:started'));
});

test('the workflow reads the queue that setup.mjs declares and binds the two routing keys', () => {
  const queue = node('ExcursionEvent').parameters.queue;
  assert.equal(queue, 'n8n.coldchain-alerts');
  const setup = read('setup.mjs');
  assert.ok(setup.includes(`'${queue}'`));
  assert.ok(setup.includes("'coldchain.excursion.started'") && setup.includes("'coldchain.excursion.closed'"));
  assert.ok(!setup.includes("'coldchain.excursion.detected'"), 'the quarantine event is not for n8n');
  // The Helm chart loads the same queue, bindings, dead-letter queue and policy into the broker.
  const rabbit = readFileSync(join(here, '..', 'helm', 'yawar', 'templates', 'rabbitmq.yaml'), 'utf8');
  assert.ok(rabbit.includes(queue) && rabbit.includes('coldchain.excursion.started')
    && rabbit.includes('coldchain.excursion.closed'));
  assert.ok(!rabbit.includes('coldchain.excursion.detected'));
});

test('a failed alert is nacked, redelivered a bounded number of times and then dead-lettered, never acked and lost', () => {
  // n8n 2.49.9 RabbitMQ trigger: "executionFinishes" acks even when the execution failed (the alert would be lost);
  // "executionFinishesSuccessfully" nacks it with requeue. The queue's delivery limit then bounds the loop.
  assert.equal(node('ExcursionEvent').parameters.options.acknowledge, 'executionFinishesSuccessfully');
  assert.equal(node('ExcursionEvent').parameters.options.parallelMessages, 1);
  const setup = read('setup.mjs');
  assert.match(setup, /DELIVERY_LIMIT = (\d+)/);
  assert.ok(setup.includes("'delivery-limit': DELIVERY_LIMIT") && setup.includes("'dead-letter-exchange': ''"));
  assert.ok(setup.includes('`${name}.dlq`'));
  // The chart declares the same limit, the same dead-letter queue and the same policy.
  const limit = setup.match(/DELIVERY_LIMIT = (\d+)/)[1];
  const rabbit = readFileSync(join(here, '..', 'helm', 'yawar', 'templates', 'rabbitmq.yaml'), 'utf8');
  assert.ok(rabbit.includes(`"delivery-limit" ${limit}`));
  assert.ok(rabbit.includes('n8n.coldchain-alerts.dlq') && rabbit.includes('"dead-letter-exchange" ""'));
});

test('Telegram is tried first and an email follows when it fails or is not configured', () => {
  const next = (from, output) => workflow.connections[from].main[output].map((c) => c.node);
  assert.deepEqual(next('Channel', 0), ['Send Telegram']);
  assert.deepEqual(next('Channel', 1), ['Send Email']);
  assert.deepEqual(next('Send Telegram', 0), ['Mark alerted']);
  assert.deepEqual(next('Send Telegram', 1), ['Send Email']);
  assert.deepEqual(next('Send Email', 0), ['Mark alerted']);
  assert.equal(node('Send Telegram').onError, 'continueErrorOutput');
  assert.equal(node('Send Email').onError, undefined, 'a failed email must fail the execution so the message is nacked');
  assert.equal(node('Channel').parameters.conditions.conditions[0].leftValue, '__ALERT_CHANNEL__');
});

test('the credentials of the workflow exist in start.mjs and no secret is in the file', () => {
  const start = read('start.mjs');
  for (const credential of Object.values(workflow.nodes.flatMap((n) => Object.values(n.credentials ?? {})))) {
    assert.ok(start.includes(`'${credential.id}'`), credential.id);
  }
  const json = read('excursion-alerts.json');
  assert.ok(!/\d{6,}:[A-Za-z0-9_-]{20,}/.test(json), 'a Telegram bot token');
  assert.ok(json.includes('__MAIL_FROM__') && json.includes('__ADMIN_EMAIL__') && json.includes('__TELEGRAM_CHAT_ID__'));
  assert.ok(start.includes("'excursion-alerts.json'") && start.includes(workflow.id));
});

test('the alert only goes after the dedupe and is marked only after sending', () => {
  const order = ['ExcursionEvent', 'Deduplicate', 'Format alert', 'Channel'];
  for (let i = 0; i < order.length - 1; i += 1) {
    assert.deepEqual(workflow.connections[order[i]].main[0].map((c) => c.node), [order[i + 1]]);
  }
  assert.ok(!node('Deduplicate').parameters.jsCode.includes('state.alerted ='), 'Deduplicate must not write');
  assert.ok(node('Mark alerted').parameters.jsCode.includes('state.alerted = alerted'));
});

test('the Helm copy of the workflow is the same file (a symlink, like its siblings)', () => {
  const chart = join(here, '..', 'helm', 'yawar', 'files', 'n8n', 'excursion-alerts.json');
  assert.equal(readFileSync(chart, 'utf8'), read('excursion-alerts.json'));
});
