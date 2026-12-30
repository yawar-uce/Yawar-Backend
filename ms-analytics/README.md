# ms-analytics

The history of what happened in the network, as figures: stock, donations, expiry, demand, alerts and campaigns, and
the forecast of the demand (YAW-DOC-07 §7.3.8, EP-08, RF-32…RF-36). It keeps a copy of the events of the other
services, without personal data, and answers the dashboard from it.

- Port **8089**, package `ec.yawar.analytics`, hexagonal layout (`domain`, `application`, `infrastructure`,
  `interfaces`) checked by `ArchitectureTest`.
- Database: **ClickHouse** `analytics_db`, through its HTTP interface with the HTTP client of the JDK. There is no
  driver and no JDBC on the classpath (`NoJdbcTest`), and only the package `infrastructure.clickhouse` may open an
  HTTP connection.
- No PostgreSQL: the service starts without a `DataSource` and without the outbox and inbox tables of
  `yawar-platform`, of which it uses the envelope, the consumer template and the tracing.
- It talks to the other services through RabbitMQ only (C-02). Contracts: `docs/openapi/ms-analytics.yaml` and
  `docs/asyncapi/ms-analytics.yaml`.
- Security: resource server for Keycloak tokens (audience `yawar-api`). The probes, `/info` and `/v3/api-docs` are
  public; every other path is denied until it has its own rule.

## Configuration

Everything comes from the environment; nothing in `application.yml` is a credential.

| Variable | Default | Meaning |
|---|---|---|
| `ANALYTICS_PORT` | `8089` | HTTP port |
| `ANALYTICS_DB_URL` | `http://localhost:8123` | HTTP interface of ClickHouse |
| `ANALYTICS_DB_NAME`, `ANALYTICS_DB_USER` | `analytics_db`, `analytics_app` | database and account; never the account `default` |
| `ANALYTICS_DB_PASSWORD` | none: required | password of the account |
| `ANALYTICS_CACHE_TTL` | `5s` | for how long the same question of the indicators gets the same answer; `0s` turns it off |
| `ANALYTICS_MAX_CONCURRENT_READS` | `8` | queries of the indicators that run in ClickHouse at once |
| `yawar.analytics.demo.seed` | `20260101` | seed of the fictitious demand |
| `yawar.analytics.demo.generate` | `false` | `true` only in the run of the command that generates it |
| `ANALYTICS_DEMO_PUBLISH_SHORTAGES` | `false` | `yawar.analytics.demo.publish-shortages`: publish the shortages of the fictitious demand too, always with `demo: true` |
| `ANALYTICS_TRAINING_CRON` | `0 0 6 * * *` | when the training of the week is asked for (America/Guayaquil); `-` never |
| `yawar.analytics.training.datasets` | `REAL` | datasets the weekly training covers |
| `ANALYTICS_PUBLICATIONS_CRON` | `*/15 * * * * *` | when a round of the relay runs; `-` never |
| `ANALYTICS_ARCHIVE_CRON` | `0 30 6 * * *` | when the month that ended is archived if it is not yet (America/Guayaquil); `-` never |
| `ANALYTICS_ARCHIVE_STORE` | `folder` | where the archive files are kept: `folder` or `s3` |
| `ANALYTICS_ARCHIVE_FOLDER` | a folder under the temporary one | the folder of the files when the store is `folder`; give it a volume |
| `ANALYTICS_ARCHIVE_S3_BUCKET`, `ANALYTICS_ARCHIVE_S3_REGION` | empty | required when the store is `s3`; there is no setting for a key |
| `ANALYTICS_ARCHIVE_S3_PREFIX` | `analytics/` | put before the name of every file in the bucket |
| `ANALYTICS_ARCHIVE_S3_ENDPOINT` | empty | only for an S3 that is not the one of AWS (a simulated one) |
| `yawar.analytics.archive.command`, `yawar.analytics.archive.month` | none | only in the run of the command that archives or restores one month |
| `RABBITMQ_*`, `KEYCLOAK_*`, `EUREKA_*`, `CONFIG_*`, `OTEL_EXPORTER_OTLP_ENDPOINT` | as in the other services | broker, tokens, discovery, configuration, traces |

`yawar.analytics.clickhouse.connect-timeout` (1 s, less than the 2 s the API Gateway waits, so the 503 of the service
arrives) and `query-timeout` (5 s) bound every call. `yawar-config` has no
file for this service: its values are here, and `application*.yml` of that repository still applies.

## ClickHouse

`ClickHouse` is the only door to the database: `query` (rows as JSON), `execute`, `insert` (one request per batch,
`JSONEachRow`) and `ping`. Values never go inside the SQL text: they travel as parameters (`{name:Type}`), escaped
the way ClickHouse reads them. The password goes in a header, never in the address.

An answer of ClickHouse is one of two things for the rest of the service:

- `ClickHouseUnavailableException`: not now. No answer, a timeout, a refused account, or one of the codes that mean
  the server is busy or short of memory (159, 202, 209, 210, 241, 242). The caller may try again later.
- `ClickHouseQueryException` with the code: the statement itself is wrong. Trying again changes nothing.

`/health/ready` includes ClickHouse (`clickHouse`), so a replica that cannot reach it gets no traffic, and comes back
alone when ClickHouse does. It does not include RabbitMQ: with the broker down the reads and the reports answer with the
figures stored so far, and only asking for a training is a 503 (`ReadinessIT`).

### Schema migrations

The schema is in `src/main/resources/db/clickhouse/V<number>__<name>.sql` and is applied at startup, before the
service takes traffic. The migrator is the service's own (`ClickHouseMigrator`): Flyway has no ClickHouse support
kept by its own team, and what is needed is small.

- Versions are `1, 2, 3…` without gaps; a file name that does not match, a gap or a repeated number stops the start.
- Statements end with `;` at the end of a line; lines that start with `--` are comments.
- Each applied file is written down in `schema_migrations` with the SHA-256 of its content. A file that changed after
  it was applied, or an applied version whose file is gone, stops the start: a new change is a new file.
- ClickHouse has no transactions over DDL: a file is recorded after its last statement, so a file that failed half
  way is run again from its first statement. Write every statement so that it can be repeated
  (`CREATE TABLE IF NOT EXISTS`, `ALTER TABLE … ADD COLUMN IF NOT EXISTS`).

## The history of events

The quorum queue `analytics.events` (with `analytics.events.retry` and `analytics.events.dlq`) is bound to
`donors.#`, `appointments.#`, `inventory.#`, `coldchain.#`, `distribution.#`, `notifications.#` and `campaigns.#` of
`yawar.events`, and never to `analytics.#`. Every event ends as one row of the table `events`.

**Where the events come from is behind a port**, `application.ingest.EventSource`. RF-32 says Kafka; today the
adapter is `infrastructure.messaging.RabbitEventSource`, and the day the events come from Kafka only that adapter
changes: the port states what any source must keep (bounded batches, confirmation after the store, one bad message
put aside alone, waiting when the store is down).

**Batches.** One consumer with a prefetch of 500: the service never holds more than one batch, however long the
queue is (with 50,000 events queued the broker never had more than 500 unacknowledged). A batch is written when it
has 500 events or after one second, in one INSERT (one per month, and a batch is nearly always of one month). The
acknowledgement leaves **after** ClickHouse confirmed the INSERT.

| What happens | What the service does |
|---|---|
| A message is not a Yawar envelope, or its date is outside 1970–2199 | It goes alone to `analytics.events.dlq`, with the reason in the header `x-yawar-error` (never a part of the message); the rest of the batch is stored |
| ClickHouse says the data of the batch is wrong | The events are written one by one; the one refused alone goes to the dead letters |
| ClickHouse is down, or refuses for any other reason | Nothing is acknowledged: the batch goes back to the queue and the reader waits `retry-delay` (5 s). No attempt is counted, so nothing goes to the dead letters however long it lasts |
| The dead letter queue does not confirm | The same: the batch goes back and is read again |
| The service dies between the INSERT and the acknowledgement | The batch comes again and is written again; it counts once |

**Counted once.** `events` is a `ReplacingMergeTree` ordered by `event_id` with one partition per month of the
event. ClickHouse drops the repeats when it merges parts, and it merges when it wants, so **every query reads
`events FINAL`**, which gives the same answer before and after a merge. The tests stop the merges to prove it.

**What is stored.** Of the envelope: `eventId`, `eventType`, `producer`, `aggregateId`, `aggregateVersion`,
`occurredAt`, `schemaVersion` and `correlationId` (not `causationId` nor `traceparent`). Of the payload, only the
members listed for that event type in `domain.event.AllowedFields`; a test compares the lists with the AsyncAPI
files of the seven services, so a new event needs a decision before the build passes. An event of a type that is
in no list is stored with its envelope and an empty payload (`known = false`).

No person is in the history:

- `donorId` and `userId` are in no list, and a listed member only keeps scalars, so nothing travels inside an
  object.
- The `aggregateId` of every `donors.*` event is the donor id: it is stored empty, for known and unknown types.
- A unit does not keep its `donationId`, nor a donation its `appointmentId`: a blood type cannot be followed back
  to an appointment.
- No free text (`label`, `pointName`, `pointAddress`).

`yawar.analytics.ingestion.batch-size` (500), `batch-wait` (1 s), `retry-delay` (5 s) and `confirm-timeout` (5 s)
change the figures above.

## The indicators

`GET /api/v1/analytics/dashboard` and `GET /api/v1/analytics/expiry-risk`, as `docs/openapi/ms-analytics.yaml`
describes them. Every figure is computed by ClickHouse from the table `events` (always `FINAL`) when it is asked for:
there is no second table to keep in step.

**The state of a unit.** Two kinds of events speak of a unit and their versions cannot be compared: its own events
(`inventory.unit.*`) carry the version of the unit; the events of a reservation that names it carry the version of the
**reservation**. They are put together with rules that never look at the order of arrival (`UnitsSql`):

1. the own state of the unit is the one of its event with the highest version;
2. a reservation stands as its event with the highest version says; of the reservations of one unit, the one that moved
   last (`occurredAt`, then its id) is the one that holds it;
3. a delivery is final; then the end of the unit by itself (expired, discarded); then a reservation that holds it
   (reserved, dispatched), unless the unit has an own event that happened later (a unit blocked afterwards was taken
   out of it); otherwise its own state. The two clocks compared are those of one service, ms-inventory; when they tie,
   the reservation wins.

`UnitStateIT` stores each story in every order of arrival (120 and 720 orders) and expects the same state.

**Unknown is not zero.** The service knows what happened since it began to listen (`dataSince`). A unit it heard of
only in part (the end of a reservation, but not its blood type) is counted in `unknownUnits`, in no blood type. An
AVAILABLE unit whose expiry has passed is not available, even before its expiry event arrives.

**Periods and weeks.** `from` and `to` are local dates of America/Guayaquil, both included, 366 days at most; a week
goes from Monday to Sunday there. An event belongs to the day and week of its `occurredAt`.

**Two datasets.** `REAL` is every event that does not say `demo: true`; `DEMO` only those that do (excursions of demo
fridges, demo campaigns). No unit, donation or low-stock alert is fictitious, so in `DEMO` they are empty.

**Time to delivery.** Requests delivered in the period whose creation is also known; exact median and 90th
percentile of the hours (interpolated between two values).

**Expiry risk.** The available units leave in the order in which they expire (FEFO) as the forecast demand asks for
them at a steady pace; a unit is at risk when the demand forecast up to its expiry does not reach it. Without a
forecast (`INSUFFICIENT_DATA`) every unit that expires within seven days is at risk.

**When ClickHouse does not answer** the reads answer 503 `analytics-unavailable` with `Retry-After: 5`, never zeros
and never a 500; `/health/ready` is 503 and `/health/live` stays 200. Both recover by themselves.

**Under load.** The same question (dataset, period, point) gets the same answer for `ANALYTICS_CACHE_TTL`; those who
ask while it is being computed wait for that one computation, and a failure is never remembered. At most
`ANALYTICS_MAX_CONCURRENT_READS` queries of the indicators run in ClickHouse at once (it refuses queries past its own
limit, and the ingestion needs room); a query that waits more than 10 s for its turn answers 503. `IndicatorsLoadIT`
measures it on every build: 100 readers over the real HTTP port, 30 000 units, p95 within 2 s.

## Fictitious data and forecast

### The dataset DEMO

The real history is short, so the forecast is shown with fictitious demand: **three years** (156 weeks) of weekly demand
for the 32 series (8 blood types × 4 components), up to the last whole week. Three years and not two, because the
seasonal method needs two whole years of weeks *before* the sixteen that choose the method and measure it.

- It is generated by a command, never when the service starts:
  `java -jar ms-analytics.jar --yawar.analytics.demo.generate=true` writes the data and the process ends. Without
  that argument the bean of the command does not even exist.
- The figures depend on the seed only (`yawar.analytics.demo.seed`, `20260101`): the same seed and the same last week
  give the same rows. Generating again replaces what was there.
- Each series is a share of the network (O positive 70 %, A positive 17 %, B positive 7 %, O negative 3 %, …; red
  cells 55 %, plasma 22 %, platelets 18 %, whole blood 5 %) of a base that grows 6 % a year, times a factor that
  repeats every year (more in the second half, a peak in December, fewer in the weeks of Carnival), plus noise. The
  rare series have many weeks of zero.
- It goes straight to its own table, `demo_demand`. It is **never published** as an event and it is never in
  `events`; no query of the dataset REAL reads that table, and a request that says `demo: true` is never REAL demand.
- With `dataset=DEMO` the dashboard shows that demand week by week (whole weeks; `requests` is 0, because no request
  is fictitious), and `dataSince` is its first week.

### The forecast

Plain Java of this service (`domain/forecast`), no library. Three strategies behind `ForecastStrategy`:

| Method | What it is | History it needs |
|---|---|---|
| `MOVING_AVERAGE` | the baseline: the mean of the last 8 weeks | 1 week |
| `HOLT` | level and trend; factors from the grid 0.1 … 0.9 | 2 weeks |
| `HOLT_WINTERS` | level, trend and an additive season of 52 weeks; factors from a small grid | 104 weeks |

The factors are those that forecast the history best one week ahead (least squared error; on a tie, the first of the
grid). `Forecaster` decides per series:

- fewer than 4 weeks: `INSUFFICIENT_DATA`, no number;
- fewer than 12: the moving average, and `shortHistory` says so;
- otherwise the last 16 weeks are split in two. The method is **chosen over the first 8** and **measured over the last
  8**, which had no part in the choice. Each of those weeks is forecast one week ahead from the weeks before it only
  (rolling origin; the method is handed a copy of the history that ends there, so it cannot see the future, and a test
  proves it by altering the future). A method replaces the baseline only if its absolute error over the 8 weeks that
  choose is strictly smaller. It can therefore do worse than the baseline in the 8 that measure: the answer carries
  both errors (`baseline`).
- a method is tried only when the history it needs is left before those 16 weeks: Holt from 20 weeks of history,
  Holt-Winters from 120. From 12 to 19 weeks the moving average stays.

What the answer carries: `wape` (always; null only if nothing at all was asked for in those weeks), `mape` without
the weeks of zero demand and `mapeSkippedWeeks` saying how many were skipped, and `intervalCoverage`, the measured
fraction of the backtest weeks that fell inside the 80 % interval. The interval is the forecast ± 1.2816 × the
one-week-ahead deviation of the method × √weeks ahead, and nothing in it is ever negative.

The demand the forecast learns from is whole weeks only (Monday to Sunday, America/Guayaquil): the week that is not
over is left out. A series starts in the first week in which its dataset has any demand; from there on a week without
requests is zero.

**Checked against values computed apart**: `src/test/reference/forecast_reference.py` (plain Python, no library)
prints every number the tests of the methods, the interval, the backtest and the choice expect.

**What comes out with the demo data** (default seed, the last 8 weeks of the 32 series, 256 weeks, of which 74 had zero
demand; `DemoForecastAccuracyTest` writes it to `target/forecast-demo-accuracy.txt`):

| Method | WAPE | MAPE | Interval coverage |
|---|---|---|---|
| `MOVING_AVERAGE` | 20.6 % | 44.4 % | 77.7 % |
| `HOLT` | 19.2 % | 47.0 % | 81.6 % |
| `HOLT_WINTERS` | 16.8 % | 43.3 % | 69.1 % |
| chosen per series | 20.3 % | 45.6 % | 76.2 % |

The moving average stays in 17 series, Holt-Winters is chosen in 8 and Holt in 7. The same weeks by blood type (four
components, 32 weeks each):

| Blood type | Units | Weeks without demand (of 32) | WAPE, chosen | WAPE, moving average | MAPE, chosen | MAPE, moving average |
|---|---|---|---|---|---|---|
| O positive | 3500 | 0 | 14.9 % | 14.9 % | 18.9 % | 18.9 % |
| A positive | 895 | 1 | 19.4 % | 19.8 % | 30.3 % | 30.6 % |
| B positive | 355 | 4 | 36.4 % | 40.6 % | 37.7 % | 42.2 % |
| O negative | 146 | 4 | 51.8 % | 54.6 % | 65.4 % | 67.6 % |
| AB positive | 64 | 10 | 78.3 % | 72.1 % | 73.0 % | 66.8 % |
| A negative | 50 | 13 | 71.0 % | 63.0 % | 57.0 % | 45.1 % |
| B negative | 29 | 16 | 100.0 % | 94.4 % | 53.7 % | 47.7 % |
| AB negative | 7 | 26 | 136.2 % | 151.8 % | 54.5 % | 61.5 % |

**RNF-14 (MAPE of 20 % or less, and better than the moving average) is NOT met with these data**; the reasons and the
proposal, pending confirmation with the professor, are in ADR-058. The generator was not tuned to lower the errors.

### Training, one at a time

A training fits every series of a dataset and leaves a **model version**: per series its method, its parameters,
the weeks it used and its errors. A model is therefore "which method for which series".

- **On demand**: `POST /api/v1/analytics/models/train` (administrator, `Idempotency-Key` required) answers `202`
  with the run and its `Location`; `GET …/models/runs/{id}` shows it `QUEUED`, `RUNNING`, `SUCCEEDED` or `FAILED`.
  The id of the run is computed from the key, so the same key is the same run without any other database; the same
  key with another body is `422`.
- **Weekly**: every replica asks every day at 06:00 for the training of the week. The id of that run is computed
  from the dataset and the Monday of the week, so only the first request of the week trains. A weekly run that
  failed is not tried again that week: ask for one by hand.
- **One at a time, with any number of replicas**: the request writes the run and sends the command
  `analytics.train` to the service itself through the queue `analytics.training`, a quorum queue with
  `x-single-active-consumer`. The broker hands its messages to one replica only, and to another one if that replica
  goes away. There is no lock in a database, and no other database.
- **A new version replaces the current one only if it is better over the same weeks.** The methods of the current
  version are fitted again to today's history and backtested over the very weeks of the candidate; the candidate
  becomes `CURRENT` (and the other `REPLACED`) only if its absolute error is strictly smaller. Otherwise it is kept
  as `REJECTED` and the forecast in force is the current version fitted to today's history. The first version is
  always the current one.
- `GET …/forecasts` and `GET …/models` read what the last training left: reading never trains. Before the first
  training every forecast is `INSUFFICIENT_DATA`. The expiry risk uses the mean of the forecast weeks of the
  current model.
- A run whose state could not even be read or written (ClickHouse away) goes back to the queue through
  `analytics.training.retry` (30 s); a message that is not a training goes to `analytics.training.dlq`.

### What it tells the other services

| Event | When | Once per |
|---|---|---|
| `analytics.forecast.updated` | a version is the current one of its dataset | dataset and version |
| `analytics.shortage.predicted` | the forecast demand of **next week** is higher than the available units that do not expire before it starts | blood type, component, week and dataset |

ClickHouse has no transactions like PostgreSQL, so there is **no transactional outbox**. Instead:

1. the training writes each message to the table `publications` **before** it writes its run as ended, with an
   `eventId` computed from what the message says (type, aggregate and version; a name-based UUID). Writing the
   same message again, in a repeated run or in another training of the same week, keeps the first one;
2. a relay publishes what waits, the oldest first, with publisher confirms, and marks each message once the
   broker confirmed it. It runs right after every training and every 15 seconds in every replica.

If the service stops before publishing, the message still waits and goes out later. If it stops after publishing
and before marking, or two replicas take the same message, it goes out more than once **with the same `eventId`**,
and the inbox of each consumer drops the repeated one. An event no queue listens to yet counts as published, as
in the outbox of the other services.

The shortages of the dataset DEMO stay inside unless `yawar.analytics.demo.publish-shortages` is `true`; when they
are published they say `demo: true`, and ms-campaigns never launches by itself a draft that comes from one. No unit
is fictitious, so with DEMO every expected demand is a shortage with `availableUnits: 0`. No message says anything of
a person.

## Reports

`GET /api/v1/analytics/reports?format=csv|pdf&from=…&to=…[&dataset=…]` gives the figures of the dashboard as a file
(roles: recruitment, logistics, administrator, auditor). `format`, `from` and `to` are required and the period covers
366 days at most, as in the dashboard. The answer is an attachment named `yawar-indicadores-<from>-<to>.<format>` with
`Cache-Control: no-store`.

- **The same figures.** The report asks the dashboard itself (same period, same dataset, same short memory) and writes
  each figure it gets as one row; nothing is computed again. `ReportsApiIT` reads the dashboard, the CSV and the PDF
  of one period and compares the three, figure by figure.
- **CSV** (RFC 4180, UTF-8, lines ended by CR LF): the header `section,indicator,bloodType,component,weekStart,value`
  and one line per figure, in the order of the dashboard. What the dashboard gives as `null` is an empty value, not a
  zero. A cell that starts with `=`, `+`, `-`, `@`, a tab or a carriage return gets an apostrophe in front, so that a
  spreadsheet shows it as text instead of running it as a formula; the blood type and the component come from events.
- **PDF** (Apache PDFBox, A4): every page has the title, the period, the dataset, when it was generated (time of
  Ecuador) and its page number; then one line per figure, with its name in Spanish. With the dataset DEMO every page
  says **DATOS FICTICIOS**. It is written with the standard Helvetica of every PDF reader, whose encoding has the
  accents and the ñ; a character outside it is written as `?` instead of failing. There is no font file in the image.

The first PDF after a start takes longer: PDFBox looks at the fonts of the system once.

## The monthly archive

Each month that ended is kept as one Parquet file, `events-<year>-<month>.parquet`, with every column of the history
(the id as text), one row per event and sorted by id.

- **ClickHouse writes and reads the file** (`FORMAT Parquet` over its HTTP interface, streamed to a temporary file):
  the service never holds the rows and has no Parquet library.
- **Behind a port.** `ArchiveStore` keeps the files: a folder (`FolderArchiveStore`, the default, for local work) or
  a bucket (`S3ArchiveStore`). The bucket is **ready but off**: it is used only with `ANALYTICS_ARCHIVE_STORE=s3`, a
  bucket and a region. No key is configured anywhere: the AWS SDK takes the credentials of the environment (in the
  cluster, the role of the machine) when it is first used. It was tested only against a simulated S3 inside the test
  (`FakeS3`), with a made-up key; it has never been run against a real bucket.
- **Once a month, tried every day.** Every replica looks each day at 06:30: if the file of last month is not there,
  it writes it. A day on which ClickHouse or the store failed is made up for the next. Two replicas at once write the
  same file. A month that has not ended in America/Guayaquil is never archived, and a month without events writes
  nothing, so a file is never replaced by an empty one.
- **Archiving removes nothing.** Dropping old partitions from ClickHouse is not done by the service.
- **Restoring** writes the events of the file again. The history keeps one row per event, so restoring a month that
  is still there, or restoring twice, changes nothing. `EventArchiveIT` archives February, empties the history,
  restores and compares the count and a hash of every column.

```bash
# One month by hand: the service does it and stops (like the command of the fictitious data).
java -jar ms-analytics.jar --yawar.analytics.archive.command=archive --yawar.analytics.archive.month=2026-11
java -jar ms-analytics.jar --yawar.analytics.archive.command=restore --yawar.analytics.archive.month=2026-11
```

Known limits: archiving again a month that lost part of its events replaces the file with the smaller one; the
default folder is under the temporary one, so without a volume the files do not outlive the container.

In the local stack the archive is the volume `analytics-archive` (`/var/lib/yawar/archive`, a folder the image
already has for the user of the service); in the chart it is an `emptyDir`, lost with the pod.

## Routes and deployment

Design: [ADR-058](../docs/adr/ADR-058-ms-analytics.md).

Routes of the API Gateway (own circuit breaker, fallback 503 problem+json, no retry). The same rows are what
`edge/routes.yaml` needs when the Edge API is the way in (YAW-261):

| Path | Methods | Roles | Service |
|---|---|---|---|
| `/api/v1/analytics/dashboard` | GET | recruitment, logistics, administrator, auditor | ms-analytics |
| `/api/v1/analytics/expiry-risk` | GET | logistics, administrator, auditor | ms-analytics |
| `/api/v1/analytics/forecasts` | GET | recruitment, logistics, administrator, auditor, agent | ms-analytics |
| `/api/v1/analytics/models` | GET | recruitment, logistics, administrator, auditor | ms-analytics |
| `/api/v1/analytics/models/train` | POST (`Idempotency-Key`) | administrator | ms-analytics |
| `/api/v1/analytics/models/runs/{id}` | GET | administrator | ms-analytics |
| `/api/v1/analytics/reports` | GET | recruitment, logistics, administrator, auditor | ms-analytics |

Helm: `ms-analytics.enabled` is `false` in every values file, and ClickHouse (a StatefulSet of one node, HTTP only)
is rendered only with the service (`deploy/helm/yawar/README.md`). There is no CronJob: the service asks for the
weekly training on its own schedule. Never installed in a cluster.

What turning it on in AWS will need (nothing of this was applied or planned):

- A repository for the image `ms-analytics` in ECR, like the other services.
- A node with 1.8 GiB to spare (768 Mi of the service + 1 Gi of ClickHouse) and 5 Gi of disk for its volume.
- For the archive in S3: a bucket, and `s3:PutObject`, `s3:GetObject` and `s3:ListBucket` on it for the role of the
  machine (`LabRole` in AWS Academy). No access key is created or stored.
- With the Edge API: the rows above in `edge/routes.yaml`.
- ms-traceability on, in that environment, to record `analytics.#`; ms-campaigns on, to open drafts from
  `analytics.shortage.predicted`.

## Running it locally

```bash
make up PROFILE=analytics        # ClickHouse, RabbitMQ, Keycloak, the platform services and ms-analytics
```

The profile starts no other business service. ClickHouse runs in its own container
(`clickhouse/clickhouse-server:26.8.75.5-alpine`) with 1 GB and the caches, pools and system tables cut down to that
size (`deploy/local/clickhouse`); only its HTTP port is published, and only on `127.0.0.1`. Its single account is the
one of this service (`ANALYTICS_DB_USER`, `ANALYTICS_DB_PASSWORD` in `deploy/local/.env`): the image removes
`default`, and the entrypoint refuses to start with an empty password before the data directory is touched.
`.github/scripts/test-local-stack.sh` checks all of it without starting anything.

Do not start the profiles `campaigns` and `analytics` together on a machine with little memory: MongoDB and ClickHouse
take 1.5 GB between them before either service starts.

## Tests

```bash
./mvnw -pl ms-analytics -am verify
```

`./mvnw -pl shortage-e2e-tests -am verify` runs the packaged jars of this service and of ms-campaigns with ClickHouse,
MongoDB and RabbitMQ and nothing else (`ShortageDraftIT`): the fictitious demand is written by the command, an
administrator trains on it, `analytics.shortage.predicted` is published with `demo: true`, and ms-campaigns opens a
draft that it does not launch although it is told to launch alone, while a shortage of real data sent by the test is
launched. About 1.5 GiB of containers.

The integration tests start ClickHouse and RabbitMQ with Testcontainers; ClickHouse gets the same image, the same
1 GiB and the same settings files as the local stack. Time is a fixed clock.
