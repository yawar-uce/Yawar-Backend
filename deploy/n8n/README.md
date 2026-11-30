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
| Login | `N8N_OWNER_EMAIL` / `N8N_OWNER_PASSWORD` in `deploy/local/.env` | Secret `n8n-secrets` | Secret `n8n-secrets` |
| Mail | Mailpit http://localhost:8025 | Mailpit in the cluster | Gmail, Secret `keycloak-smtp` |
| Recipient | `N8N_ADMIN_EMAIL` | `n8n.adminEmail` in `values-qa.yaml` | `n8n.adminEmail` in `values-prod.yaml`; empty = the Gmail account itself |

## Local
```bash
make up PROFILE="platform automation"     # keys N8N_* of .env.example; the defaults work without them
```
Open http://localhost:5678 and log in (default `admin@yawar.lab` / `Change-me-n8n-1`).

## qa and production
The deployment installs n8n with the chart. The host is the URL in the summary of the `deploy` run. The login is
generated once; read it on the control-plane node (SSH as in [DEPLOYMENT.md](../../docs/DEPLOYMENT.md), or SSM Session
Manager), with `yawar-production` for production:
```bash
for key in N8N_OWNER_EMAIL N8N_OWNER_PASSWORD; do
  sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-qa get secret n8n-secrets \
    -o go-template="{{.data.$key | base64decode}}{{\"\n\"}}"
done
```
qa mailbox, from your computer (keep it running and open http://localhost:8025):
```bash
ssh -i labsuser.pem -L 8025:127.0.0.1:8025 ubuntu@<Elastic IP> \
  sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-qa port-forward svc/mailpit 8025:8025
```

## Show it working
1. Log in to n8n and open the workflow **Notify staff when a donor registers**: it is published (active).
2. In the web app, create an account (Register), confirm the email (local and qa: the link is in Mailpit; production:
   in the real mailbox) and sign in. The first visit creates the donor profile, which publishes `DonorRegistered`.
3. Within a few seconds the email **Yawar: new donor registered** arrives at the recipient.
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
- The owner account comes from the environment: change the password in the Secret (or `.env`) and restart; it cannot be
  changed in the editor. Do not change `N8N_ENCRYPTION_KEY`: the stored credentials become unreadable.
- Restart in Kubernetes: `kubectl -n <namespace> rollout restart statefulset n8n`. Every new deployment restarts it.
- Logs: `kubectl -n <namespace> logs statefulset/n8n -c n8n` (`-c rabbitmq-setup`, `-c proxy`).
- A failed email shows as a failed execution; the message is not delivered again, use **Retry** on the execution.
- Every new donor sends one email, also those that the load tests create (qa: Mailpit). Gmail limits the number of
  messages per day.
