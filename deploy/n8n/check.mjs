// Post-deploy check, run inside the n8n container (deploy/aws/node-notifications.sh): the workflows are active and
// their published versions have the sender and the recipient of the environment. Never prints an address.
//
// Env: MAIL_HOST, MAIL_FROM, MAIL_ADMIN (as start.mjs). Argument --external-mail: Mailpit is an error (qa, production).
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const WORKFLOWS = [
  { id: 'yawarDonorReg001', name: 'donor' },
  { id: 'yawarColdChain001', name: 'cold-chain alert' },
];
/** The n8n binary of the n8nio/n8n image, by absolute path: what runs does not depend on PATH. */
const N8N_BIN = '/usr/local/bin/n8n';
const n8n = (...args) => execFileSync(N8N_BIN, args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
const problems = [];

const active = n8n('list:workflow', '--active=true', '--onlyId').split('\n');
const work = mkdtempSync(join(tmpdir(), 'yawar-'));
try {
  for (const { id, name } of WORKFLOWS) {
    if (!active.includes(id)) problems.push(`the ${name} workflow is not active`);
    const file = join(work, `${id}.json`);
    n8n('export:workflow', `--id=${id}`, '--published', `--output=${file}`);
    const [workflow] = [JSON.parse(readFileSync(file, 'utf8'))].flat();
    const mail = workflow.nodes.find((node) => node.type === 'n8n-nodes-base.emailSend').parameters;
    const from = process.env.MAIL_FROM || 'n8n@yawar.lab';
    if (mail.fromEmail !== from) problems.push(`the sender of the ${name} workflow is not MAIL_FROM`);
    if (mail.toEmail !== (process.env.MAIL_ADMIN || from)) {
      problems.push(`the recipient of the ${name} workflow is not MAIL_ADMIN`);
    }
  }
} finally {
  rmSync(work, { recursive: true, force: true });
}
if (process.argv.includes('--external-mail') && ['', 'mailpit'].includes(process.env.MAIL_HOST || '')) {
  problems.push('n8n sends to Mailpit: this environment needs a real mail server');
}

if (problems.length > 0) {
  console.error(`n8n check failed: ${problems.join('; ')}`);
  process.exit(1);
}
console.log('n8n check: workflows active, sender and recipient as in the Secret');
