# deploy/n8n

Demo automation (YAW-218, ADR-010): when a donor registers, n8n emails the administrator.

```
ms-donors --outbox--> yawar.events (donors.donor.registered) --> queue n8n.donor-registered
  --> n8n: DonorRegistered -> Format message -> Send Email
```
The email says `New donor registered: <donorId> at <occurredAt>`. The event carries identifiers only, so no personal
data reaches n8n or the mailbox (LOPDP).

| File | Use |
|---|---|
| `donor-registered.json` | the workflow; `__MAIL_FROM__` and `__ADMIN_EMAIL__` are filled in at start; no credentials inside |
| `setup.mjs` | before n8n: queue, binding and the broker user `n8n`, which may only read that queue |
| `start.mjs` | n8n entry point: owner account, credentials and workflow from the environment, then `n8n start` |
| `nginx.conf` | Kubernetes sidecar that serves n8n under `/n8n/` |

| | local | qa | production |
|---|---|---|---|
| Editor | http://localhost:5678 | `https://<host>/n8n/` | `https://<host>/n8n/` |
| Login | `N8N_OWNER_EMAIL` / `N8N_OWNER_PASSWORD` in `deploy/local/.env` | environment secrets `N8N_OWNER_EMAIL` / `N8N_OWNER_PASSWORD` | environment secrets `N8N_OWNER_EMAIL` / `N8N_OWNER_PASSWORD` |
| Mail | Mailpit http://localhost:8025 | Gmail, Secret `n8n-smtp` | Gmail, Secret `n8n-smtp` |
| Recipient | `N8N_ADMIN_EMAIL` | environment secret `N8N_ADMIN_EMAIL` | environment secret `N8N_ADMIN_EMAIL` |

## Local
```bash
make up PROFILE="platform automation"     # keys N8N_* of .env.example; the defaults work without them
```
Open http://localhost:5678 and log in (default `admin@yawar.lab` / `Change-me-n8n-1`).

## qa and production
The deployment installs n8n with the chart. The host is the URL in the summary of the `deploy` run. Log in with the
secrets `N8N_OWNER_EMAIL` and `N8N_OWNER_PASSWORD` of the GitHub environment
([DEPLOYMENT.md](../../docs/DEPLOYMENT.md)). The password needs 8 to 64 characters with at least one number and one
uppercase letter; the run stops at its first step otherwise ([check-owner.sh](check-owner.sh)). To change the login,
change the secrets and deploy again: the Secret `n8n-secrets` is updated and n8n restarts with the new owner login.

### Email
n8n sends through `smtp.gmail.com:587` (STARTTLS) with the account of the environment secrets `SMTP_USER` and
`SMTP_PASSWORD` (a Google [app password](../keycloak/README.md#create-the-secret)) to the address of the secret
`N8N_ADMIN_EMAIL`; the variable `SMTP_FROM` is optional. Set them in the GitHub environments `qa` and `production`
([DEPLOYMENT.md](../../docs/DEPLOYMENT.md)). Each deployment writes them to the Secret `n8n-smtp` and restarts n8n.
The repository is public: keep the addresses in secrets, which the run logs mask (the value of `SMTP_FROM` shows).

Keycloak in qa does not use that account: its emails stay in Mailpit. From your computer (keep it running and open
http://localhost:8025):
```bash
ssh -i labsuser.pem -L 8025:127.0.0.1:8025 ubuntu@<Elastic IP> \
  sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-qa port-forward svc/mailpit 8025:8025
```

## Show it working
1. Log in to n8n and open the workflow **Notify staff when a donor registers**: it is published (active).
2. In the web app, create an account (Register), confirm the email (local and qa: the link is in Mailpit; production:
   in the real mailbox) and sign in. The first visit creates the donor profile, which publishes `DonorRegistered`.
3. Within a few seconds the email **Yawar: new donor registered** arrives at the recipient (local: Mailpit; qa and
   production: the real mailbox, look in spam too).
4. In n8n, **Executions** shows a green (successful) run; open it to see the three steps and their data.

Evidence for YAW-218: a screenshot of that execution and one of the email.

## The workflow
It is imported and published on every start of n8n, so the file in Git wins: changes made in the editor to this
workflow are lost at the next start. To keep a change, download the workflow, put `__MAIL_FROM__` and
`__ADMIN_EMAIL__` back and commit it. Other workflows you create are kept (volume `n8n-data`, in Kubernetes a
persistent volume).

Manual import (an n8n started without `start.mjs`): create a RabbitMQ and an SMTP credential, **Import from File** in a
new workflow, select the credentials in the first and last node, replace the two placeholders and **Publish**.

## Operation
- The owner account comes from the environment and cannot be changed in the editor: change the environment secrets and
  deploy (local: `.env` and restart). Do not change `N8N_ENCRYPTION_KEY`: the stored credentials become unreadable.
- Restart in Kubernetes: `kubectl -n <namespace> rollout restart statefulset n8n`. Every new deployment restarts it.
- Logs: `kubectl -n <namespace> logs statefulset/n8n -c n8n` (`-c rabbitmq-setup`, `-c proxy`).
- A failed email shows as a failed execution; the message is not delivered again, use **Retry** on the execution.
- Every new donor sends one email, and Gmail limits the messages per day. The `deploy` run therefore removes the
  binding of the queue before the end-to-end and load tests of qa and restores it afterwards
  ([node-notifications.sh](../aws/node-notifications.sh)): a donor who registers during those minutes sends nothing.
  Running `make e2e` or `make load` against qa by hand does send email (up to 300 in the stress test).
