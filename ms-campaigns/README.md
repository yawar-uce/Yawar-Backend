# ms-campaigns

Donation campaigns for a blood type that is running short (YAW-DOC-07 §7.3.7, EP-06): a stock alert or a shortage
forecast opens a draft, the staff of recruitment reviews and launches it, the donors who allowed communications get
one invitation, and the campaign counts the appointments and donations that followed.

- Port **8088**, package `ec.yawar.campaigns`, hexagonal layout (`domain`, `application`, `infrastructure`,
  `interfaces`) checked by `ArchitectureTest`.
- Database: **MongoDB** `campaigns_db`, a replica set (transactions), through
  [`yawar-platform-mongo`](../yawar-platform-mongo): outbox, relay, idempotent inbox. No JDBC on the classpath
  (`NoJdbcTest`).
- It talks to the other services through RabbitMQ only (C-02). Contracts: `docs/openapi/ms-campaigns.yaml` and
  `docs/asyncapi/ms-campaigns.yaml`.
- Security: resource server for Keycloak tokens (audience `yawar-api`). The probes, `/info` and `/v3/api-docs` are
  public; every other path is denied until it has its own rule.

## Configuration

Everything comes from the environment; nothing in `application.yml` is a credential.

| Variable | Default | Meaning |
|---|---|---|
| `CAMPAIGNS_PORT` | `8088` | HTTP port |
| `CAMPAIGNS_DB_URI` | built from the parts below | the whole MongoDB connection string (what the chart sets) |
| `CAMPAIGNS_DB_HOST`, `CAMPAIGNS_DB_PORT`, `CAMPAIGNS_DB_NAME`, `CAMPAIGNS_DB_USER` | `localhost`, `27017`, `campaigns_db`, `campaigns_app` | parts of the connection string |
| `CAMPAIGNS_DB_PASSWORD` | none: required | password of the account; letters, digits and `- . _ ~` only (it goes inside the string) |
| `CAMPAIGNS_DB_OPTIONS` | `directConnection=true`, 1 s to find a server (less than the 2 s the API Gateway waits, so the 503 arrives), 2 s to connect, 5 s per operation, 20 connections | options of the connection string |
| `CAMPAIGNS_CONTACT_KEY` | none: required | secret the donor ids are hashed with before they are stored; 32 characters or more, and the service does not start without it. With another key the donors invited before are not recognized |
| `CAMPAIGNS_AUTO_LAUNCH` | `false` | launch an automatic campaign alone when its number of donors arrives (see below) |
| `RABBITMQ_*`, `KEYCLOAK_*`, `EUREKA_*`, `CONFIG_*`, `OTEL_EXPORTER_OTLP_ENDPOINT` | as in the other services | broker, tokens, discovery, configuration, traces |

`yawar-config` has no file for this service: its values are here, and `application*.yml` of that repository still
applies.

## Campaigns

A campaign goes `DRAFT → READY → ACTIVE → CLOSED`, or to `CANCELLED` from any of the first three; any other change
answers 409 `invalid-campaign-transition`. The API is in `docs/openapi/ms-campaigns.yaml` and the messages in
`docs/asyncapi/ms-campaigns.yaml`.

- **One open campaign per blood type and point.** A partial unique index (`uq_campaign_open`) holds it, not a read:
  of two simultaneous creations one wins and the other answers 409 `campaign-already-open`.
- **The number of donors** is asked from ms-donors with the command `donors.resolve-audience` when a draft is born,
  when its blood type or point change and on `POST /{id}/audience`. Its answer (queue `campaigns.commands`) makes the
  draft `READY`. This service never sees who the donors are at that step, only how many.
- **Drafts born from alerts** (queue `campaigns.alerts`): `inventory.stock.critical` creates one for that blood type
  and bank, `analytics.shortage.predicted` one for that blood type and every point. Nothing is created while a
  campaign is open for the same blood type and point, nor until `auto-draft-wait` (7 days) after the last one ended.
- **Nothing is launched alone** unless `yawar.campaigns.auto-launch` is true. Then a draft born from an alert is
  launched when its number arrives, if it has from 1 to `auto-launch-max` donors (200). A draft born from fictitious
  data (`demo`) is never launched alone, and one made by hand is launched by hand.
- **The texts are fixed templates** in Spanish, versioned in the code (`CampaignTemplates`): no free text, no blood
  type of a person, no promise and no pressure. A test reads every template against a list of words.
- **A campaign ends** by hand (`MANUAL`), when its last day passes (`EXPIRED`; a job closes them every
  `expiry-cron`, 5 minutes) or because nobody was left to invite (`NO_RECIPIENTS`); `closeReason` says which.

| Setting (`yawar.campaigns.*`) | Default | Meaning |
|---|---|---|
| `auto-launch` | `false` | launch a draft born from an alert when its number arrives |
| `auto-launch-max` | `200` | the most donors a campaign may have to be launched alone |
| `auto-draft-wait` | `P7D` | wait after a campaign ended before an alert creates the next draft for that blood type and point |
| `expiry-cron` | `0 */5 * * * *` | when the expired campaigns are closed; `-` turns it off |
| `sweep-cron` | `0 */5 * * * *` | when what a launch or a cancellation left half done is finished (see below); `-` turns it off |
| `invitations.interval` | `P30D` | the least time between two invitations to the same donor, whatever the campaign |
| `invitations.contact-key` | `CAMPAIGNS_CONTACT_KEY` | the secret of the keyed hash of the donor ids |
| `invitations.command-retention` | `PT30M` | how long a published command with a donor id stays in the outbox; over `PT50M` the service does not start |
| `invitations.purge-cron` | `0 */10 * * * *` | when those commands are deleted; `-` turns it off |

## Invitations

Launching a campaign asks ms-donors again who may be invited (`donors.resolve-audience`, mode `LAUNCH`): since the
count a donor may have withdrawn the permission. The request answers 202 at once; the donors arrive later, in pages
of at most 200 ids (queue `campaigns.commands`), at least once and in any order.

- **One invitation per donor every 30 days**, whatever the campaign. The collection `contacts` has one document per
  donor invited lately, and its `_id` is the key of the donor: a reservation is one upsert that only matches a donor
  who is free or held by the same launch, so of two campaigns launched at once the unique index of `_id` gives each
  donor to one of them. MongoDB deletes the document when the 30 days pass (TTL index).
- **No donor id is stored.** The key is `HMAC-SHA256(donorId)` with `CAMPAIGNS_CONTACT_KEY`. The id only travels in the
  command `notifications.send-invitation`, which names the invitation and the donor and nothing of the campaign, in a
  conversation of its own (a new `correlationId`, no `causationId`). Those commands are deleted from the outbox 30
  minutes after they were published, by a job that runs every 10 minutes: no id outlives the hour. `InvitationPurgeIT`
  and `LaunchAtScaleIT` search every document of every collection after the purge.
- **A page is all or nothing**: its invitations, their commands and the mark of the page are one transaction. Only
  the reservations are written apart, and the page that comes back after a failure finds them as its own
  (`LaunchCrashIT`). A page delivered or answered twice invites nobody twice.
- **Nobody to invite**: with a count of zero the launch answers 409 `campaign-without-recipients`. If the pages of the
  launch leave nobody (permissions withdrawn, or everybody invited lately) the campaign closes itself with
  `NO_RECIPIENTS`: it never stays active and empty.
- **Cancelling an active campaign** stops what has not left: the commands that still wait in the outbox are deleted,
  their invitations become `CANCELLED` and their donors are free at once. What already left is not taken back.
- **`donors.consent.revoked`** (queue `campaigns.donors`) with `COMMUNICATIONS` or `DATA_PROCESSING` erases the
  contact of that donor and takes the key out of the invitations, which still count. A command that still waits is
  stopped by ms-notifications, which checks the consent just before sending.
- **A sweep** finishes what was left half done: an ACTIVE campaign whose pages all arrived with nobody to invite (its
  last two pages were handled at the same moment and neither saw the other) is closed, and the waiting invitations of
  a campaign cancelled in the last day are stopped again.

## Results

`GET /api/v1/campaigns/{id}/results` gives six totals and never a donor: `recipients` = `pending` + `invited` +
`notSent`, then `appointments` and `donations`.

- **Invited** is an invitation ms-notifications says went out (`campaigns.invitation-outcome` with `SENT`, queue
  `campaigns.commands`). Only then the donor waits the 30 days, counted from that moment. `FAILED`,
  `SKIPPED_CONSENT` and `SKIPPED_OPT_OUT` count as not sent and free the donor at once. An invitation ends once; an
  outcome wins over a cancellation that came too late to stop the command, and never touches the donor another
  campaign holds meanwhile.
- **Appointments** are the invited donors with an appointment booked between their invitation and the end of the
  campaign (queue `campaigns.appointments`). A moved appointment counts once, a cancelled one is taken back, and
  its **donation** counts also when it comes after the end. ms-appointments promises no order, so every event
  leaves the same result wherever it falls: the first booking is the one with the lowest version seen, the state
  is the one of the highest version of the appointment (a move, `cancelled` with `RESCHEDULED`, changes nothing)
  and a donation is final. The appointment counts for the last invitation its donor had when it was first booked;
  that is decided when the booking is processed, with the instant the event carries.
- **What is stored of an appointment** (YAW-430, ADR-059): `HMAC(appointmentId)` as the id, its state, two
  versions, the key of its donor and the invitation it counts for. **No instant**: next to the ledger, which names
  the donor, the instant of a booking said whose appointment it was. The collection is clustered by `_id`, so its
  natural order says nothing either, and the metrics of the MongoDB commands are off. Neither the id of
  ms-appointments nor the id of the donor. Of a donor nobody invited, nothing.
- **The id of an invitation** that travels to ms-notifications is `publicId`; `_id` is private. `publicId` is set
  to null when the outcome arrives, or after 24 hours (`yawar.campaigns.invitations.id-retention`); then the
  invitation stays as it is.
- **A donor who withdraws the consent or deletes the account** leaves, of the appointments that count, an
  anonymous tally each (state, invitation, campaign); the rest is deleted. The totals do not change.
- **Small numbers**: a total between 1 and 4 could point at one person. The auditor and the administrator read the
  donors in the ledger of ms-traceability, so they get it masked: `{"value": null, "masked": true}` in the results and
  `"total": null, "masked": true` in the `audience` of every answer with a campaign. So does everybody in
  `campaigns.campaign.closed`. Only recruitment gets the number; with several roles the strictest rule wins. The
  service decides it, not the screen.
- **90 days after a campaign was closed or cancelled** its invitations lose the key of their donor
  (`yawar.campaigns.invitations.erase-cron`, every night; `-` turns it off) and its appointments become tallies.
  The totals do not change and are frozen: what arrives later for those appointments can no longer be counted.
- **A database from before YAW-430** is cleaned when the service starts (`StoredDataMigration`); start one replica
  first.

## Routes and deployment

Design: [ADR-057](../docs/adr/ADR-057-ms-campaigns.md).

Routes of the API Gateway (own circuit breaker, fallback 503 problem+json, no retry). The same rows are what
`edge/routes.yaml` needs when the Edge API is the way in (YAW-261):

| Path | Methods | Roles | Service |
|---|---|---|---|
| `/api/v1/campaigns` | GET | recruitment, administrator, auditor | ms-campaigns |
| `/api/v1/campaigns` | POST (`Idempotency-Key`) | recruitment, administrator | ms-campaigns |
| `/api/v1/campaigns/templates` | GET | recruitment, administrator, auditor | ms-campaigns |
| `/api/v1/campaigns/{id}` | GET | recruitment, administrator, auditor | ms-campaigns |
| `/api/v1/campaigns/{id}` | PUT (`If-Match`) | recruitment, administrator | ms-campaigns |
| `/api/v1/campaigns/{id}/audience` | POST | recruitment, administrator | ms-campaigns |
| `/api/v1/campaigns/{id}/launch`, `/cancel`, `/close` | POST (`If-Match`) | recruitment, administrator | ms-campaigns |
| `/api/v1/campaigns/{id}/results` | GET | recruitment, administrator, auditor | ms-campaigns |
| `/api/v1/notifications/campaigns/unsubscribe` | POST | none: public, throttled | ms-notifications |

The public route is limited per address by ms-notifications, so whatever stands in front must pass the address of the
client in `X-Forwarded-For`.

Helm: `ms-campaigns.enabled` is `false` in every values file, and MongoDB (a StatefulSet, replica set of one node) is
rendered only with the service (`deploy/helm/yawar/README.md`). Never installed in a cluster.

What turning it on in AWS will need (nothing of this was applied or planned):

- A repository for the image `ms-campaigns` in ECR, like the other services.
- Room on a node for the requests of the two pods: 896 Mi of memory and 150m of CPU (limits 1280 Mi), and a volume of
  2 Gi for MongoDB with the storage class the cluster already uses.
- The Secrets `mongodb-secrets` and `ms-campaigns-secrets`, which `create-secrets.sh` creates and keeps.
  `CAMPAIGNS_CONTACT_KEY` must never change: with another key the donors invited before are not recognized.
- No managed database: MongoDB runs in the cluster, as TimescaleDB does. A backup of its volume is not defined yet.
- With the Edge API: the rows above in `edge/routes.yaml`, and the address of the client forwarded to the cluster.
- ms-notifications and ms-traceability on, in that environment: the first sends the invitations, the second records
  `campaigns.#`.

## Local

```bash
make up PROFILE=campaigns        # MongoDB, RabbitMQ, config-server, discovery-service and ms-campaigns
curl http://localhost:8088/health/ready
```

`/health/ready` includes MongoDB and not RabbitMQ: with the broker down the API still answers, and what it has to say
waits in the outbox until the broker is back (`ReadinessIT`).

MongoDB runs in its own container (`mongo:8.0.40`, 512 MB, WiredTiger cache 0.25 GB) as a replica set of one node
with access control. Its entrypoint (`deploy/local/mongodb/`) refuses an empty password, initiates the replica set
and creates the account `campaigns_app`, which can only read and write `campaigns_db`. An `.env` written before this
service needs two new lines, `MONGO_ADMIN_PASSWORD` and `CAMPAIGNS_DB_PASSWORD` (see `.env.example`); without them
the other profiles work as before and MongoDB refuses to start.

## Tests

```bash
./mvnw -B -pl ms-campaigns -am verify      # unit + integration (Docker: MongoDB 8.0 and RabbitMQ 4.2) + coverage gate
.github/scripts/test-local-stack.sh        # the compose profile and the MongoDB entrypoint, without starting anything
.github/scripts/test-campaigns-chart.sh    # the chart: off in qa and production, MongoDB only with the service
make e2e E2E_TESTS='Campaigns*E2E'         # through the gateway, on a running stack; skipped without the service
make load-campaigns SHORT=true             # k6, reads only
```

Time is a test clock (`AbstractCampaignsIT`); no test waits for a date to come.
