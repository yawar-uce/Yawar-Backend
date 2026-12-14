// Entry point of the n8n container (docker compose and Helm, YAW-218, YAW-243): creates the RabbitMQ, SMTP and
// Telegram credentials and the workflows from the environment, publishes them and starts n8n with its owner account.
// It runs on every start, so Git and the Secrets stay the source of truth.
//
// Env: N8N_ENCRYPTION_KEY, N8N_INSTANCE_OWNER_EMAIL, N8N_OWNER_PASSWORD, N8N_RABBITMQ_PASSWORD, RABBITMQ_VHOST,
//      MAIL_HOST, MAIL_PORT
//      N8N_RABBITMQ_USER (n8n), RABBITMQ_HOST (rabbitmq), MAIL_USER and MAIL_PASSWORD (empty = no authentication),
//      MAIL_FROM (n8n@yawar.lab), MAIL_ADMIN (recipient; empty = MAIL_FROM)
//      TELEGRAM_BOT_TOKEN and TELEGRAM_CHAT_ID: both set, the cold-chain alerts go to that chat and a Telegram failure
//      falls back to email; either empty, they go by email only.
import { execFileSync, spawn } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const WORKFLOWS = [
  { id: 'yawarDonorReg001', file: 'donor-registered.json' },
  { id: 'yawarColdChain001', file: 'excursion-alerts.json' },
];
/** The n8n binary of the n8nio/n8n image, by absolute path: what runs does not depend on PATH. */
const N8N_BIN = '/usr/local/bin/n8n';
const bcrypt = createRequire('/usr/local/lib/node_modules/n8n/package.json')('bcryptjs');

const env = (name, fallback) => {
  const value = process.env[name] || fallback;
  if (value === undefined) throw new Error(`${name} is required`);
  return value;
};
env('N8N_ENCRYPTION_KEY'); // without it n8n would invent one and could not read the stored credentials again
env('N8N_INSTANCE_OWNER_EMAIL');

const mailFrom = env('MAIL_FROM', 'n8n@yawar.lab');
const telegram = Boolean(process.env.TELEGRAM_BOT_TOKEN && process.env.TELEGRAM_CHAT_ID);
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
    // Always created, with placeholders when Telegram is not configured (n8n refuses a node without a chat id): the
    // channel is then email and the workflow never reaches the Telegram node.
    id: 'yawarTelegram001', name: 'Yawar Telegram', type: 'telegramApi',
    data: { accessToken: telegram ? env('TELEGRAM_BOT_TOKEN') : 'not-configured', baseUrl: 'https://api.telegram.org' },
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
const here = dirname(fileURLToPath(import.meta.url));
const fill = (file) => readFileSync(join(here, file), 'utf8')
  .replaceAll('__MAIL_FROM__', () => inJson(mailFrom))
  .replaceAll('__ADMIN_EMAIL__', () => inJson(env('MAIL_ADMIN', mailFrom)))
  .replaceAll('__ALERT_CHANNEL__', () => (telegram ? 'telegram' : 'email'))
  .replaceAll('__TELEGRAM_CHAT_ID__', () => inJson(telegram ? env('TELEGRAM_CHAT_ID') : 'not-configured'));

const n8nEnv = {
  ...process.env,
  N8N_INSTANCE_OWNER_MANAGED_BY_ENV: 'true',
  N8N_INSTANCE_OWNER_FIRST_NAME: 'Yawar',
  N8N_INSTANCE_OWNER_LAST_NAME: 'Admin',
  N8N_INSTANCE_OWNER_PASSWORD_HASH: bcrypt.hashSync(env('N8N_OWNER_PASSWORD'), 10),
};
// n8n keeps what it needs in its own encrypted store: the plain passwords are not passed on.
for (const name of ['N8N_OWNER_PASSWORD', 'N8N_RABBITMQ_PASSWORD', 'MAIL_PASSWORD', 'TELEGRAM_BOT_TOKEN']) {
  delete n8nEnv[name];
}

const work = mkdtempSync(join(tmpdir(), 'yawar-'));
const n8n = (...args) => execFileSync(N8N_BIN, args, { stdio: 'inherit', env: n8nEnv });
try {
  writeFileSync(join(work, 'credentials.json'), JSON.stringify(credentials), { mode: 0o600 });
  n8n('import:credentials', `--input=${join(work, 'credentials.json')}`);
  for (const { id, file } of WORKFLOWS) {
    writeFileSync(join(work, file), fill(file));
    n8n('import:workflow', `--input=${join(work, file)}`);
    n8n('publish:workflow', `--id=${id}`);
  }
} finally {
  rmSync(work, { recursive: true, force: true });
}

const server = spawn(N8N_BIN, ['start'], { stdio: 'inherit', env: n8nEnv });
for (const signal of ['SIGINT', 'SIGTERM']) process.on(signal, () => server.kill(signal));
server.on('exit', (code) => process.exit(code ?? 1));
