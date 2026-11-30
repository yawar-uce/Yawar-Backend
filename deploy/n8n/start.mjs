// Entry point of the n8n container (docker compose and Helm, YAW-218): creates the RabbitMQ and SMTP credentials and
// the demo workflow from the environment, publishes it and starts n8n with its owner account. It runs on every start,
// so Git and the Secrets stay the source of truth.
//
// Env: N8N_ENCRYPTION_KEY, N8N_INSTANCE_OWNER_EMAIL, N8N_OWNER_PASSWORD, N8N_RABBITMQ_PASSWORD, RABBITMQ_VHOST,
//      MAIL_HOST, MAIL_PORT
//      N8N_RABBITMQ_USER (n8n), RABBITMQ_HOST (rabbitmq), MAIL_USER and MAIL_PASSWORD (empty = no authentication),
//      MAIL_FROM (n8n@yawar.lab), MAIL_ADMIN (recipient; empty = MAIL_FROM)
import { execFileSync, spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const WORKFLOW_ID = 'yawarDonorReg001';
const bcrypt = createRequire('/usr/local/lib/node_modules/n8n/package.json')('bcryptjs');

const env = (name, fallback) => {
  const value = process.env[name] || fallback;
  if (value === undefined) throw new Error(`${name} is required`);
  return value;
};
env('N8N_ENCRYPTION_KEY'); // without it n8n would invent one and could not read the stored credentials again
env('N8N_INSTANCE_OWNER_EMAIL');

const mailFrom = env('MAIL_FROM', 'n8n@yawar.lab');
const mailPort = Number(env('MAIL_PORT'));
const credentials = [
  {
    id: 'yawarRabbitMq001', name: 'Yawar RabbitMQ', type: 'rabbitmq',
    data: {
      hostname: env('RABBITMQ_HOST', 'rabbitmq'), port: 5672, ssl: false, vhost: env('RABBITMQ_VHOST'),
      username: env('N8N_RABBITMQ_USER', 'n8n'), password: env('N8N_RABBITMQ_PASSWORD'),
    },
  },
  {
    id: 'yawarSmtp0000001', name: 'Yawar SMTP', type: 'smtp',
    // secure = TLS from the first byte (port 465). On 587 the connection is upgraded with STARTTLS.
    data: {
      host: env('MAIL_HOST'), port: mailPort, secure: mailPort === 465,
      user: env('MAIL_USER', ''), password: env('MAIL_PASSWORD', ''),
    },
  },
];

// Values are inserted as JSON string content.
const inJson = (value) => JSON.stringify(value).slice(1, -1);
const workflow = readFileSync(join(dirname(fileURLToPath(import.meta.url)), 'donor-registered.json'), 'utf8')
  .replaceAll('__MAIL_FROM__', () => inJson(mailFrom))
  .replaceAll('__ADMIN_EMAIL__', () => inJson(env('MAIL_ADMIN', mailFrom)));

const n8nEnv = {
  ...process.env,
  N8N_INSTANCE_OWNER_MANAGED_BY_ENV: 'true',
  N8N_INSTANCE_OWNER_FIRST_NAME: 'Yawar',
  N8N_INSTANCE_OWNER_LAST_NAME: 'Admin',
  N8N_INSTANCE_OWNER_PASSWORD_HASH: bcrypt.hashSync(env('N8N_OWNER_PASSWORD'), 10),
};
// n8n keeps what it needs in its own encrypted store: the plain passwords are not passed on.
for (const name of ['N8N_OWNER_PASSWORD', 'N8N_RABBITMQ_PASSWORD', 'MAIL_PASSWORD']) delete n8nEnv[name];

const work = mkdtempSync(join(tmpdir(), 'yawar-'));
const n8n = (...args) => execFileSync('n8n', args, { stdio: 'inherit', env: n8nEnv });
try {
  writeFileSync(join(work, 'credentials.json'), JSON.stringify(credentials), { mode: 0o600 });
  writeFileSync(join(work, 'workflow.json'), workflow);
  n8n('import:credentials', `--input=${join(work, 'credentials.json')}`);
  n8n('import:workflow', `--input=${join(work, 'workflow.json')}`);
  n8n('publish:workflow', `--id=${WORKFLOW_ID}`);
} finally {
  rmSync(work, { recursive: true, force: true });
}

const server = spawn('n8n', ['start'], { stdio: 'inherit', env: n8nEnv });
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => server.kill(signal));
server.on('exit', (code) => process.exit(code ?? 1));
