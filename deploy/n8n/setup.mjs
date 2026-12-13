// One-shot RabbitMQ setup for n8n (YAW-218, YAW-243), run before n8n by docker compose and by an init container: the
// queue of each workflow bound to yawar.events, and a broker user that can only read those queues. Idempotent.
//
// Env: RABBITMQ_ADMIN_USER, RABBITMQ_ADMIN_PASSWORD, RABBITMQ_VHOST, N8N_RABBITMQ_PASSWORD
//      RABBITMQ_API (default http://rabbitmq:15672), N8N_RABBITMQ_USER (default n8n)
const QUEUES = [
  { name: 'n8n.donor-registered', routingKeys: ['donors.donor.registered'] },
  // ms-cold-chain (ADR-049): the alert when a fridge goes out of range and the "resolved" one. A failed alert is nacked
  // by the workflow (trigger mode "executionFinishesSuccessfully"); the broker redelivers it up to DELIVERY_LIMIT times
  // and then moves it to <queue>.dlq for manual review. That is declared as a policy and not as queue arguments, so
  // that a queue which already exists is not refused for having other arguments; the Helm chart declares the same.
  { name: 'n8n.coldchain-alerts', routingKeys: ['coldchain.excursion.started', 'coldchain.excursion.closed'],
    deadLetter: true },
];
const DELIVERY_LIMIT = 5;

const env = (name, fallback) => {
  const value = process.env[name] || fallback;
  if (!value) throw new Error(`${name} is required`);
  return value;
};
const api = env('RABBITMQ_API', 'http://rabbitmq:15672');
const vhost = encodeURIComponent(env('RABBITMQ_VHOST'));
const user = env('N8N_RABBITMQ_USER', 'n8n');
const password = env('N8N_RABBITMQ_PASSWORD');
const admin = Buffer.from(`${env('RABBITMQ_ADMIN_USER')}:${env('RABBITMQ_ADMIN_PASSWORD')}`).toString('base64');

async function call(method, path, body) {
  const res = await fetch(`${api}/api/${path}`, {
    method,
    headers: { Authorization: `Basic ${admin}`, 'Content-Type': 'application/json' },
    body: body && JSON.stringify(body),
    signal: AbortSignal.timeout(10_000),
  });
  if (!res.ok) throw new Error(`${method} /api/${path}: ${res.status} ${await res.text()}`);
}

// The vhost appears a moment after the broker starts.
for (let attempt = 1; ; attempt += 1) {
  try {
    await call('GET', `vhosts/${vhost}`);
    break;
  } catch (error) {
    if (attempt >= 60) throw error;
    await new Promise((resolve) => setTimeout(resolve, 3000));
  }
}

// Same declaration as yawar-platform (durable topic exchange), so either side may create it first.
await call('PUT', `exchanges/${vhost}/yawar.events`, { type: 'topic', durable: true });
for (const { name, routingKeys, deadLetter } of QUEUES) {
  if (deadLetter) {
    await call('PUT', `queues/${vhost}/${name}.dlq`, { durable: true, arguments: { 'x-queue-type': 'quorum' } });
    await call('PUT', `policies/${vhost}/${name.replaceAll('.', '-')}-delivery`, {
      pattern: `^${name.replaceAll('.', '\\.')}$`,
      'apply-to': 'queues',
      priority: 0,
      definition: { 'delivery-limit': DELIVERY_LIMIT, 'dead-letter-exchange': '', 'dead-letter-routing-key': `${name}.dlq` },
    });
  }
  await call('PUT', `queues/${vhost}/${name}`, { durable: true, arguments: { 'x-queue-type': 'quorum' } });
  for (const routingKey of routingKeys) {
    await call('POST', `bindings/${vhost}/e/yawar.events/q/${name}`, { routing_key: routingKey });
  }
  console.log(`queue ${name} bound to yawar.events (${routingKeys.join(', ')})`);
}
await call('PUT', `users/${encodeURIComponent(user)}`, { password, tags: '' });
const readable = QUEUES.map(({ name }) => name.replaceAll('.', '\\.')).join('|');
await call('PUT', `permissions/${vhost}/${encodeURIComponent(user)}`,
  { configure: '^$', write: '^$', read: `^(${readable})$` });
console.log(`user ${user} may read those queues only`);
