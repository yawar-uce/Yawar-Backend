# ms-notifications

Turns the events of Yawar into messages: Telegram or email for the donors, and an inbox in the app for the donors and the
staff. Java 21, Spring Boot 4.1, hexagonal, PostgreSQL (`notifications_db`), Redis, RabbitMQ through the inbox and the
outbox of `yawar-platform`. Decisions: [ADR-055](../docs/adr/ADR-055-ms-notifications.md).

- REST contract: [`docs/openapi/ms-notifications.yaml`](../docs/openapi/ms-notifications.yaml).
- Events: [`docs/asyncapi/ms-notifications.yaml`](../docs/asyncapi/ms-notifications.yaml).

## Who is told what
| Event | Who | Leaves the app |
|---|---|---|
| appointment booked or moved, point closed, donation recorded | the donor | yes |
| 24 hours before an appointment | the donor | yes |
| can donate again (only from not eligible to eligible, and with `COMMUNICATIONS`) | the donor | yes |
| request reserved, dispatched, delivered, rejected, cancelled, failed | the hospital of the request; `failed` also logistics | no |
| an administrator asks them to contact the blood bank: a fixed text, never why | the donor | yes |
| critical stock (grouped for 15 minutes) | logistics, administrators | no |
| ms-campaigns asks to invite them to a campaign (with `COMMUNICATIONS`, and unless they turned the invitations off) | the donor | yes, after everything else |

## How it works
1. The event writes the message in the inbox and a pending delivery, in one transaction.
2. The sender takes the pending ones with `FOR UPDATE SKIP LOCKED`, checks the consent again and sends. Telegram has 3
   tries and then falls back to email, which has 5. A 429 pauses the channel for as long as Telegram asks.
3. `notifications.notification.sent` or `.failed` tells the result through the outbox: ids, channel and kind.

A delivery that ends as `EXPIRED` was about an appointment that had already begun.

## Invitations of campaigns
ms-campaigns sends one command `notifications.send-invitation` for each donor, with the text of a template. This
service never learns the campaign, and what it answers never names the donor.

- The invitation is written in the inbox, with the link to book (`/donor/points`), and goes out by the channel of the
  donor with the same tries, limits and fallback to email as every message.
- `COMMUNICATIONS` and the switch of the donor are looked at when the command arrives and again just before sending.
- One answer for each invitation, `campaigns.invitation-outcome`, when nothing else can happen to it: `SENT`, `FAILED`
  (the tries ran out or there is no address), `SKIPPED_CONSENT` or `SKIPPED_OPT_OUT`. Invitations publish neither
  `notifications.notification.sent` nor `.failed`, and the delivery log lists them without the donor: a campaign asks
  for one blood type, so who was invited would tell the type of a donor.
- **They go out last.** They share the limit of Telegram with the messages of the appointments, so the sender takes
  them only when nothing else is due (`delivery.priority`). A 429 is not a try: with thousands queued, none is lost.
- **Stopping them** changes `campaignInvitations` in the settings and nothing else: the consent and the messages of
  the appointments stay. Three ways: the switch in `PUT /settings`, where it is also turned on again; the button
  «No quiero más invitaciones» under each invitation in Telegram; and the link at the end of each email,
  `/unsubscribe#<code>`, to a page of the web app. Mail filters open the links they see, so opening it stops nothing:
  only the `POST` that the page sends when the person confirms does. A code is random (256 bits), stored as its
  SHA-256, good once and for 90 days; the answer is the same whether it works or not.
- With the account, the switch and the codes are deleted, and an invitation that still waited ends `SKIPPED_CONSENT`.

## Routes (for the edge, YAW-261)
All but the last need a token. The gateway and the service apply the same roles. "Every person" is every role but `agent`.

| Method and path (`/api/v1/notifications`…) | Roles |
|---|---|
| `GET` (the base path), `GET /unread-count`, `POST /{id}/read`, `POST /read-all` | every person |
| `GET`, `PUT /settings`; `POST /telegram-links`; `DELETE /telegram-link` | donor |
| `GET /deliveries` | auditor, administrator |
| `GET`, `POST /contact-requests` (it needs `Idempotency-Key`) | administrator |
| `POST /campaigns/unsubscribe` | none: public |

`POST /campaigns/unsubscribe` is limited by the service to 10 requests a minute for each address. The address is the
last one a proxy with a private address added to `X-Forwarded-For` (`server.forward-headers-strategy: native`), so the
edge has to forward that header and must not let a client reach the service without passing through it.

`GET /ws` opens the WebSocket. It has no token in the request: the first frame brings it, and the service closes who sends
none in 5 seconds. The edge must let it through without authorization, allow connections of hours (there is a ping every 30
seconds) and keep it on the host of the load balancer, because an HTTP API does not carry WebSocket.

## Settings
| Variable | Default | Use |
|---|---|---|
| `NOTIFICATIONS_PORT` | 8086 | HTTP port |
| `NOTIFICATIONS_DB_*` | local PostgreSQL | datasource and login |
| `NOTIFICATIONS_CONTACT_KEY` | none: the service does not start | encrypts the contacts; at least 32 characters, never changes |
| `NOTIFICATIONS_TELEGRAM_BOT_TOKEN`, `NOTIFICATIONS_TELEGRAM_BOT_NAME` | none: only email | the bot, created with @BotFather; not the one of n8n |
| `NOTIFICATIONS_SMTP_HOST`, `_PORT`, `_USER`, `_PASSWORD`, `_AUTH`, `_STARTTLS` | local Mailpit | mail server |
| `NOTIFICATIONS_MAIL_FROM` | `Yawar <no-reply@yawar.local>` | sender |
| `NOTIFICATIONS_WEB_URL` | `http://localhost:5173` | the web app, for the links |
| `NOTIFICATIONS_REMINDER_LEAD` | `24h` | how long before the appointment |
| `NOTIFICATIONS_BLOOD_BANK_CONTACT` | empty | name, phone and email of the blood bank, the end of the text that asks a donor to contact it: set it in every real environment |
| `NOTIFICATIONS_LOOKBACK_RETENTION_ENABLED`, `NOTIFICATIONS_LOOKBACK_RETENTION_PERIOD`, `NOTIFICATIONS_LOOKBACK_KEY` | `false`, none, none | restricted retention. **Leave it off**: [ADR-056](../docs/adr/ADR-056-contact-after-deletion.md) lists what is pending |
| `REDIS_*`, `RABBITMQ_*`, `KEYCLOAK_*`, `EUREKA_*`, `CONFIG_*` | as every service | platform |

## Run and test
```bash
make up PROFILE="platform notifications"     # the messages arrive at Mailpit, http://localhost:8025
./mvnw -pl ms-notifications -am verify
```
To try Telegram, put the token and the name of a test bot in `deploy/local/.env`, which git ignores.

## Donors that already exist
ms-donors published them before this service had a queue. After the first deployment, once and only if they have to be
known here, ms-donors can publish them again: it takes the donors whose snapshot was never published.

```sql
-- donors_db. Not run by anything: it is a step for a person.
UPDATE donor SET eligibility_published_at = NULL WHERE anonymized_at IS NULL;
```
This brings `userId` and whether they can donate, and tells nobody that they can donate again: a first snapshot is not a
change. Their consents given before are not in it: `COMMUNICATIONS` stays as not given until they change it.

## Before it is deployed
`ms-notifications.enabled` is `false` in the Helm chart, so no environment runs it. To turn it on, Terraform needs:
- an ECR repository `yawar/ms-notifications`;
- a node with room for 100m of CPU and 512 to 768 Mi of memory, with its label and taint, or a place on an existing one;
- up to 8 more connections in RDS, and a way out to the internet for Telegram (443) and the mail server (587).

The bot is given to `create-secrets.sh` in `NOTIFICATIONS_TELEGRAM_BOT_TOKEN` and `NOTIFICATIONS_TELEGRAM_BOT_NAME`.
