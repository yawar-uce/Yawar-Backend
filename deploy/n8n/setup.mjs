// One-shot RabbitMQ setup for n8n (YAW-218), run before n8n by docker compose and by an init container: the queue of
// the demo workflow bound to yawar.events, and a broker user that can only read that queue. Idempotent.
//
// Env: RABBITMQ_ADMIN_USER, RABBITMQ_ADMIN_PASSWORD, RABBITMQ_VHOST, N8N_RABBITMQ_PASSWORD
//      RABBITMQ_API (default http://rabbitmq:15672), N8N_RABBITMQ_USER (default n8n)
const QUEUE = 'n8n.donor-registered';
const ROUTING_KEY = 'donors.donor.registered';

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
await call('PUT', `queues/${vhost}/${QUEUE}`, { durable: true, arguments: { 'x-queue-type': 'quorum' } });
await call('POST', `bindings/${vhost}/e/yawar.events/q/${QUEUE}`, { routing_key: ROUTING_KEY });
await call('PUT', `users/${encodeURIComponent(user)}`, { password, tags: '' });
await call('PUT', `permissions/${vhost}/${encodeURIComponent(user)}`,
  { configure: '^$', write: '^$', read: '^n8n\\.donor-registered$' });
console.log(`queue ${QUEUE} bound to yawar.events (${ROUTING_KEY}); user ${user} may read it`);
