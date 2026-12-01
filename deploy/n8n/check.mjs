// Post-deploy check, run inside the n8n container (deploy/aws/node-notifications.sh): the donor workflow is active and
// its published version has the sender and the recipient of the environment. Never prints an address.
//
// Env: MAIL_HOST, MAIL_FROM, MAIL_ADMIN (as start.mjs). Argument --external-mail: Mailpit is an error (qa, production).
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';

const WORKFLOW_ID = 'yawarDonorReg001';
const n8n = (...args) => execFileSync('n8n', args, { encoding: 'utf8', stdio: ['ignore', 'pipe', 'pipe'] });
const problems = [];

if (!n8n('list:workflow', '--active=true', '--onlyId').split('\n').includes(WORKFLOW_ID)) {
  problems.push('the donor workflow is not active');
}
const work = mkdtempSync(join(tmpdir(), 'yawar-'));
try {
  const file = join(work, 'published.json');
  n8n('export:workflow', `--id=${WORKFLOW_ID}`, '--published', `--output=${file}`);
  const [workflow] = [JSON.parse(readFileSync(file, 'utf8'))].flat();
  const mail = workflow.nodes.find((node) => node.type === 'n8n-nodes-base.emailSend').parameters;
  const from = process.env.MAIL_FROM || 'n8n@yawar.lab';
  if (mail.fromEmail !== from) problems.push('the sender of the workflow is not MAIL_FROM');
  if (mail.toEmail !== (process.env.MAIL_ADMIN || from)) {
    problems.push('the recipient of the workflow is not MAIL_ADMIN');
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
console.log('n8n check: workflow active, sender and recipient as in the Secret');
