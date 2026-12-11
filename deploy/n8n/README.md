# deploy/n8n

Two workflows. The first, a demo (YAW-218, ADR-010): when a donor registers, n8n emails the administrator. The second,
the alert of the cold chain (YAW-243, ADR-049, [below](#cold-chain-alerts)): when a fridge goes out of range, and when
it is back, n8n tells logistics on Telegram, or by email.

```
ms-donors --outbox--> yawar.events (donors.donor.registered) --> queue n8n.donor-registered
  --> n8n: DonorRegistered -> Limit notifications -> Format message -> Send Email
```
The email says `New donor registered: <donorId> at <occurredAt>`. The event carries identifiers only, so no personal
data reaches n8n or the mailbox (LOPDP).

**Not every registration is emailed** (node *Limit notifications*):
- accounts of the automated tests never are: `ms-donors` marks their events `testAccount: true` (email in
  `example.test`, property `yawar.donors.test-email-domains`; the address does not travel);
- for the rest, at most 5 emails in 10 minutes and 50 in 24 hours, so no burst can use up the daily limit of the mail
  account. The next email says how many were not emailed; those are not sent later.

| File | Use |
|---|---|
| `donor-registered.json` | the workflow; `__MAIL_FROM__` and `__ADMIN_EMAIL__` are filled in at start; no credentials inside |
| `excursion-alerts.json` | the cold-chain workflow; `__MAIL_FROM__`, `__ADMIN_EMAIL__`, `__ALERT_CHANNEL__` and `__TELEGRAM_CHAT_ID__` are filled in at start; no credentials inside |
| `excursion-alerts.test.mjs` | `node --test deploy/n8n/*.test.mjs` (CI): dedupe, texts, routing and consistency with `setup.mjs`, the chart and `start.mjs` |
| `setup.mjs` | before n8n: the queues, their bindings and the broker user `n8n`, which may only read those queues |
| `start.mjs` | n8n entry point: owner account, credentials and workflow from the environment, then `n8n start` |
| `check.mjs` | after a deployment: the workflow is active, with the sender and recipient of the environment |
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
`SMTP_PASSWORD` (a Google [app password](../keycloak/README.md#create-the-secret)), from `SMTP_USER` to the address of
the secret `N8N_ADMIN_EMAIL`. Set them in the GitHub environments `qa` and `production`
([DEPLOYMENT.md](../../docs/DEPLOYMENT.md)). Every deployment writes them to the Secret `n8n-smtp`, restarts n8n, which
imports the workflow with them, and checks the result. Mailpit and the `@yawar.lab` addresses are for local use only.
The repository is public: keep the addresses in secrets, which the run logs mask.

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
   production: the real mailbox, look in spam too). Use an address outside `example.test`, and mind the limit above.
4. In n8n, **Executions** shows a green (successful) run; open it to see the four steps and their data.

Evidence for YAW-218: a screenshot of that execution and one of the email.

## The workflow
It is imported and published on every start of n8n, and every deployment restarts n8n, so the file in Git wins:
changes made in the editor to this workflow are lost at the next start. To keep a change, download the workflow, put `__MAIL_FROM__` and
`__ADMIN_EMAIL__` back and commit it. Other workflows you create are kept (volume `n8n-data`, in Kubernetes a
persistent volume).

Manual import (an n8n started without `start.mjs`): create a RabbitMQ and an SMTP credential, **Import from File** in a
new workflow, select the credentials in the first and last node, replace the two placeholders and **Publish**.

## Cold-chain alerts
```
ms-cold-chain --outbox--> yawar.events (coldchain.excursion.started | .closed) --> queue n8n.coldchain-alerts
  --> n8n: ExcursionEvent -> Deduplicate -> Format alert -> Channel -> Telegram (email if it fails) -> Mark alerted
```
n8n consumes the RabbitMQ event: ms-cold-chain never calls n8n, so detection and ingestion do not depend on it. The
queue gets `started` (the alert, at the first out-of-range reading) and `closed` (the "resolved" one); `detected`
(allowed time exceeded) is for the quarantine in ms-inventory. The messages carry ids, the label of the fridge and
temperatures only (contract: `docs/asyncapi/ms-cold-chain.yaml`).
- **Failed alert: redelivered, then parked.** The trigger acknowledges in mode `executionFinishesSuccessfully`: a failed
  execution is nacked, never acknowledged and lost (the default `executionFinishes` would acknowledge it). The broker
  redelivers it up to 5 times (policy `delivery-limit`) and then moves it to the queue `n8n.coldchain-alerts.dlq`,
  which nothing consumes: inspect it in the RabbitMQ management UI and publish the message again to
  `yawar.events` once the channel works. The policy is declared by `setup.mjs` and by the chart with the same values.
- **Never twice.** *Deduplicate* identifies an alert by excursion id and kind (`started` or `closed`), so a redelivered
  or repeated event is dropped; *Mark alerted* records it only after the channel confirmed it, so an alert that failed is
  alerted when the message comes back. The memory is the workflow's static data (a week, 5000 alerts at most), kept
  in n8n's database: it survives a restart and the re-import of the workflow at start (checked with real containers).
  A `closed` that arrives before its `started` is sent once, worded "already resolved", and the `started` is dropped,
  so a resolved alert is never followed by an alert. An excursion detected late (`detectedLate`) is worded LATE, and one
  that started more than a day ago is not paged.
- **Channel.** With `TELEGRAM_BOT_TOKEN` and `TELEGRAM_CHAT_ID` (local: `deploy/local/.env`; Kubernetes: the optional
  Secret `n8n-telegram` with those two keys) the alert goes to that chat, and an email to `N8N_ADMIN_EMAIL` follows if
  Telegram fails. Without them it goes by email only. The token is never in the repository nor in the workflow: it is a
  credential that `start.mjs` creates from the environment.
- No webhook is involved, so there is no secret header to configure.

Try it locally: `make up PROFILE="platform coldchain automation coldchain-simulator"` with the simulator set to
`SIMULATOR_SCENARIO=EXCURSION` (see `coldchain-simulator/README.md`), then look for the mail in Mailpit.

## Operation
- The owner account comes from the environment and cannot be changed in the editor: change the environment secrets and
  deploy (local: `.env` and restart). Do not change `N8N_ENCRYPTION_KEY`: the stored credentials become unreadable.
- Restart in Kubernetes: `kubectl -n <namespace> rollout restart statefulset n8n`. Every new deployment restarts it.
- Logs: `kubectl -n <namespace> logs statefulset/n8n -c n8n` (`-c rabbitmq-setup`, `-c proxy`).
- A failed email shows as a failed execution and the message comes back (see "Failed alert" above); after the fifth
  failure it waits in `n8n.coldchain-alerts.dlq`.
- The queue and its binding are RabbitMQ definitions of the chart, loaded by the broker when it starts; `setup.mjs`
  declares them too before n8n starts. Locally only `setup.mjs` does.
- After every deployment, [node-notifications.sh](../aws/node-notifications.sh) (`ACTION=check`) fails the run unless the
  binding exists, the queue has exactly one consumer, and the published workflow is active with the right addresses.
- qa: while the end-to-end and load tests run, n8n is stopped. Afterwards the script waits until `ms-donors` has
  published every event of its outbox (15 minutes at most), empties the queue and only then starts n8n; donors who
  registered meanwhile are not notified. If the outbox does not drain, n8n stays stopped and the run fails; the next
  deployment starts it again.
- Running `make e2e` or `make load` against qa by hand sends no email: their accounts are test accounts.
