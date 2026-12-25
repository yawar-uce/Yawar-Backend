# ADR-058: ms-analytics: ClickHouse over HTTP, events from RabbitMQ, an allow-list, publishing without an outbox

- Status: Proposed (local draft; the service is off in every environment)
- Date: 2026-12-25
- Related: YAW-417 to YAW-423; YAW-DOC-07 §7.3.8 (EP-08, RF-32 to RF-36); ADR-020 (no REST between services), ADR-054,
  ADR-057; LOPDP art. 10 (minimization) and 26 (health data)

## Context
The service keeps what happened in the network to count it: stock, donations, expiry, demand, alerts, campaigns. It
also forecasts the weekly demand and warns when a blood type will run short. It reads the events of every other
service, so it is the place where personal data would pile up if nothing stopped them, and it is the only service
without PostgreSQL, so it has neither the outbox nor the inbox of `yawar-platform`.

## Decision

### 1. ClickHouse, through its HTTP interface
The documentation gives this service ClickHouse. It is used over HTTP with the HTTP client of the JDK: no driver and
no JDBC on the classpath (`NoJdbcTest`), and only `infrastructure.clickhouse` may open a connection (ArchUnit). Values
travel as query parameters, never glued into a statement.

- Image `clickhouse/clickhouse-server:26.8.75.5-alpine`, the current stable when the service was written, pinned in
  the tests, the local stack and the chart. One node, 1 GiB, with its caches, pools and query limits cut to that size.
  Its only account is the one of the service; `default` is removed and the entrypoint refuses to start otherwise.
- **Own migrator.** Flyway keeps ClickHouse outside its maintained databases, so a small migrator runs the files of
  `db/clickhouse` in order: versions without gaps, a SHA-256 per file in `schema_migrations`, and a changed or
  missing file stops the start.
- **Delivery is at least once and ClickHouse has no transactions.** Every table is a `ReplacingMergeTree` keyed by an
  id, a change of state is the same row written again with a higher revision, and every query reads `FINAL`, so the
  answer is the same before and after ClickHouse merges the repeats.

### 2. The events come from RabbitMQ, not from Kafka: pending confirmation with the professor
RF-32 says the history is read "from Kafka" (`yawar.events.history`, the CDC of the outbox). Here the service reads
`analytics.events`, a queue bound to the prefixes of the other services on `yawar.events`, in batches of 500 events
or 1 second, acknowledged only after ClickHouse confirmed the batch. The reasons: Kafka and Debezium run only with
the cold chain, so the topic does not exist in the environments where this service could run first, and RabbitMQ
already delivers every event. **This departs from the requirement and is pending confirmation with the professor.**

How it would be changed: the reading sits behind the port `EventSource` (`RabbitEventSource` is its only adapter).
A `KafkaEventSource` that reads `yawar.events.history`, hands batches to the same `EventReading` and commits its
offsets after the batch is stored replaces it, with the consumer group as the equivalent of the queue. The domain,
the allow-list, the store and the queries do not change; the envelope would be read from the columns of the outbox
row instead of the AMQP body. The queue and its bindings would be deleted.

### 3. An allow-list of fields per event type
`AllowedFields` lists, for each event type, the members of the payload that are stored. Anything not listed is
dropped before it reaches ClickHouse, and an unknown type is stored with its envelope and no payload. `donorId` and
`userId` are in no list; the `aggregateId` of the `donors.*` events, which is the donor, is stored empty;
`causationId` and `traceparent` are not stored. A list of what is allowed fails closed when a producer adds a field;
a list of what is forbidden would not. One test publishes every listed type with a donor id in every place it could
hide and reads the whole table. The service never binds `analytics.#`: it does not read itself.

### 4. Publishing without an outbox
The service publishes `analytics.forecast.updated`, `analytics.shortage.predicted` and `analytics.model.trained`.
Without a transaction that covers the data and an outbox row, it does this:

1. The training writes each message to the table `publications` **before** it writes the run as finished. The id of
   the message is derived from its type, aggregate and version, so writing it again is the same row.
2. A relay publishes what is pending with publisher confirms and then marks it. It runs after each training and every
   15 seconds in every replica.

A crash before publishing sends the message once, later. A crash after publishing and before marking sends it twice
with the same `eventId` and the same bytes; two replicas at once may do the same. Consumers are idempotent by
`eventId`, as with the outbox. What is lost compared with the outbox: nothing is ordered across messages, and a
message with no queue bound counts as published (the platform outbox does the same).

Trainings run one at a time across replicas without another database: a request is a command of the service to
itself on a queue with `x-single-active-consumer`, and the run of a week has an id derived from the dataset and the
Monday, so the weekly request made by every replica every day trains once. No CronJob.

### 5. Fictitious data, kept apart
The network has too little history to forecast. A generator with a fixed seed writes three years (156 weeks) of weekly demand to
its own table under the dataset `DEMO`; no event is invented. Every query, model, run and forecast carries its
dataset and the two never mix. A PDF of the fictitious data says "DATOS FICTICIOS" on every page; a shortage
computed from them is not published unless `yawar.analytics.demo.publish-shortages` is on, always says `demo: true`,
and ms-campaigns never launches by itself a draft born from one (ADR-057).

### 6. The forecast and its metrics
Three methods per series (blood type and component): the mean of the last 8 weeks as the baseline, Holt, and
Holt-Winters with a season of 52 weeks. Each series keeps the method with the lowest error in a rolling backtest of
one week ahead. A new model replaces the current one only when its absolute error is strictly lower **on the same
weeks**, with the methods of the current one refitted to today's history; otherwise the current one stays.

With the fictitious data (default seed, 256 backtest weeks):

| Method | WAPE | MAPE | Coverage of the 80 % interval |
|---|---|---|---|
| Moving average | 20.6 % | 44.4 % | 77.7 % |
| Holt | 19.2 % | 47.0 % | 81.6 % |
| Holt-Winters | 16.8 % | 43.3 % | 69.1 % |
| Chosen per series | 16.0 % | 40.4 % | 78.1 % |

WAPE is the figure to read: MAPE is inflated by the rare types, which ask for 0 to 2 units a week (74 weeks without
demand are skipped). The interval of Holt-Winters covers less than its nominal 80 %. These figures describe the
generator, not the network.

### 7. Reports and the archive
A report asks the dashboard and writes its figures, so the CSV, the PDF and the dashboard cannot differ; CSV cells
that a spreadsheet would run are neutralised. The PDF is written with Apache PDFBox 3.0.8 and the standard Helvetica
(no font file). Each month that ended is archived as a Parquet file that ClickHouse writes and reads, behind the
port `ArchiveStore`: a folder, or S3 with the AWS SDK for Java 2.61.7 (only the synchronous client over the HTTP
client of the JDK). S3 is off and holds no key.

## Consequences
- One more engine to run: ClickHouse with 1 GiB and a volume, a StatefulSet in the chart, rendered only with the
  service.
- The figures are as fresh as the last batch: about a second behind the events.
- The same event may be published twice by this service; every consumer must be idempotent by `eventId`.
- The history starts when the queue is bound: events published before are not there (Kafka would have them).
- A failed weekly training is not retried that week; an administrator asks for one.

## Pending
- **RabbitMQ instead of Kafka: to be confirmed with the professor.**
- The service is `enabled: false` in the chart and no environment runs it. Nothing was applied in AWS.
- With the Edge API (ADR-051), its routes need their rows in `edge/routes.yaml` (list in `ms-analytics/README.md`).
- The S3 store was only run against a simulated S3 inside a test. A bucket and the permission of the machine role
  need Terraform.
- Dropping old partitions after archiving is not implemented.
