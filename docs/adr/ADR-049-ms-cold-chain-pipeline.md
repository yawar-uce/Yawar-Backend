# ADR-049: Cold chain pipeline: MQTT to Kafka to TimescaleDB, excursion detection through the outbox and in-cluster TimescaleDB

- Status: Proposed (local draft)
- Date: 2026-12-10
- Related: YAW-241, YAW-242, YAW-243, YAW-244; C-09, ADR-024, ADR-050; YAW-DOC-07 §7.3, §8.4, §12.6

## Context
The simulated IoT cold chain must ingest temperature readings from fridges, store them as a time series, detect
excursions and alert logistics. C-09 puts devices on MQTT and readings on Kafka (`coldchain.readings`). ADR-024 chose
TimescaleDB for `coldchain_db` and rejected RDS with pg_partman. The QA environment is one `t3.large` node (8 GiB), so
the memory budget is part of the decision. The Jira text and the YAW-DOC differ in some names.

## Decision
**Pipeline.** Simulator, then Mosquitto (QoS 1, persistent session, topic `yawar/coldchain/{fridgeId}/temp` as
documented, reachable only inside the cluster; accounts: see "Sensor accounts" below), then the ms-cold-chain ingestor (shared
subscription; the MQTT ack is sent only after the Kafka ack), then Kafka topic `coldchain.readings` (key `fridgeId`, 6
partitions, 7 days retention, idempotent producer, acks=all), then consumer group `coldchain-processor`.

**Storage** (`coldchain_db`, migrations V1 to V4 of ms-cold-chain, see "Migrations" below): hypertable `reading(sensor_id, ts, temperature)`,
PK(sensor_id, ts), 1-day chunks, `INSERT ... ON CONFLICT DO NOTHING` for replays;
`fridge(id, location_id, component, temp_min, temp_max)`; `excursion(id, fridge_id, started_at, ended_at, status)`;
outbox and inbox from yawar-platform. Sensor and fridge are 1:1, so the sensor id of a reading is the fridge id.
Schema decisions:
- `temperature` and the range are `DOUBLE PRECISION`: a sensor reports a measurement, not money, and the aggregate
  functions stay cheap. `location_id` is foreign data (a donation point or hospital id), so it has no foreign key.
- There is no foreign key from `reading` to `fridge`: the ingestion path must not pay a lookup per reading, and what
  to do with a reading of an unknown sensor is the processor's decision. `excursion.fridge_id` does reference `fridge`.
- Compression (segment by `sensor_id`, order by `ts DESC`) starts after 7 days, the same as the Kafka retention
  window. There is no retention policy yet: readings are kept until the data owner decides how long (open question).
- `excursion.status` is `OPEN` or `CLOSED`, with checks that an open excursion has no end and an end is not before
  the start, and a partial unique index `UNIQUE(fridge_id) WHERE status = 'OPEN'`: at most one open excursion per
  fridge even if two consumers detect it, the database arbitrates.
- `reading_5min` is a TimescaleDB continuous aggregate (min, max, avg per sensor in 5-minute buckets), refreshed
  every 5 minutes over the last hour; created `WITH NO DATA` because Flyway runs in a transaction.
- The application role is the owner of `coldchain_db` and is **not** a superuser. The image creates the extension as
  superuser at first start; the migration's `CREATE EXTENSION IF NOT EXISTS` is then a no-op.

**Excursion.** Two thresholds on sensor time, from the first out-of-range reading of a run (the as-built rule is
under "Excursion rule as built" below, which replaces the single `min-duration` of the first draft): the excursion
opens and `ExcursionStarted` (`coldchain.excursion.started`) is published for the alert (RF-29, HU-14); when it has
lasted the allowed time `TemperatureExcursionDetected` (`coldchain.excursion.detected`) is published for the
quarantine (RF-30, HU-15); returning into range closes it with its duration and publishes `ExcursionClosed`
(`coldchain.excursion.closed`). Row and outbox are written in the same transaction. The two documented names follow the
YAW-DOC; Jira says `TemperatureExcursion` and `TemperatureRecovered`, and `ExcursionStarted` is new (recorded
deviations).

**Alerts.** n8n consumes the RabbitMQ queue `n8n.coldchain-alerts` (see "Alert path as built") and sends Telegram, or
email as fallback. The payload has no personal data. This is interim: the documents route alerts through
ms-notifications.

**API** (JWT, role logistics only for now; a donor gets 403, at the API Gateway and again in the service):
`GET /api/v1/fridges` (last temperature, status, open excursion), `POST /api/v1/fridges`,
`GET /api/v1/fridges/{id}/readings?from&to`. Jira says `/units`; `/fridges` is used because it is the documented
name and "unit" is ms-inventory's blood unit (recorded deviation). The API Gateway route is as built
`Path=/api/v1/fridges/**` to `lb://ms-cold-chain`, not `/api/v1/cold-chain` as the Jira text says (second recorded
deviation): the gateway keeps the path unchanged, like for the other services. Other roles (hospital, auditor,
administrator) are added when a story needs them. The controllers arrive with YAW-242 and YAW-244; YAW-241 delivers
the security matchers and the route.

**Readiness.** `/health/ready` includes the database only: not RabbitMQ, not Kafka and not the MQTT broker. RabbitMQ
was in it until YAW-341; while it is down the outbox keeps the events and the relay publishes them later (ADR-048).
YAW-DOC-07 §9.5 says that with Kafka down the ingestor stops acknowledging MQTT: the persistent session keeps the
readings at the broker, while the REST API still answers from the database. If readiness depended on any of the three,
the pod would leave the Service and every query would fail for a fault that only affects ingestion or publication.
RabbitMQ stays visible to alert on it: the gauge `rabbitmq.connections` is 0 and the health contributor `rabbit` is
DOWN. YAW-DOC-07 §9.4 ("Health Check") and §12.3 ("Probes") still say "DB and broker" and must be corrected.

**MQTT client.** MQTT 5 over Eclipse Paho: persistent session (`cleanStart=false`, session expiry 1 h), shared
subscription `$share/coldchain-ingestors/yawar/coldchain/+/temp`, QoS 1, manual acknowledgement after the Kafka
publish, receive maximum 10 as the backpressure window (not 100: see "Ingestion as built"), automatic reconnection.
The client id is fixed
(`ms-cold-chain-ingestor`), because the persistent session belongs to the id and a restarted pod must get back its
queued messages. Consequence: **one replica**. Two pods with the same id make the broker disconnect one of them
forever; multi-replica needs one client id per replica (for example the StatefulSet ordinal), and the shared
subscription then splits the load. Mosquitto has two accounts built from environment variables at start: the ingestor
can read `yawar/coldchain/+/temp` (and `$SYS/broker/uptime` for the probe) and the sensors can only write it; anything
else is denied, anonymous access is off, and the broker bounds an offline session (20000 messages, 20 MiB).

**Kafka client.** The application declares the topic `coldchain.readings` (6 partitions, 7 days, replication 1 in
the lab); the broker has automatic creation off. The producer is idempotent with `acks=all` and a bounded block time,
so a broker outage fails the publish fast. The consumer commits offsets manually after processing (at-least-once,
duplicates absorbed by the `ON CONFLICT DO NOTHING` insert). What happens to the MQTT message when the publish fails,
how the topic is created when Kafka is down at startup and how a poison record is handled are under "Ingestion as
built". There is **no dead-letter topic**: C-09 allows no Kafka topic other than `coldchain.readings` and
`yawar.events.history`, so a poison record is counted and skipped instead of parked.

**Grafana.** A PostgreSQL datasource with a read-only role on `reading_5min`, `excursion` and `fridge`; this needs
`grafana-postgresql-datasource` removed from `disabledPlugins` (as built, together with the Prometheus data source:
see "Dashboard as built").

**Simulator.** A separate deployable `coldchain-simulator/`, plain Java 21 with Paho, 64-128 MiB, configurable number
of units and drift, forced excursion through an environment variable (see "Simulator as built").

**Placement.** `coldchain_db` stays on an in-cluster TimescaleDB (StatefulSet, pinned pg16 image, EBS gp3). RDS has
no TimescaleDB extension, and ADR-024 already rejected RDS with pg_partman, which would lose compression and
continuous aggregates and leave partitions to the application. Kafka is a single KRaft broker (replication 1, heap
about 256 MiB), not a three-broker Strimzi cluster; the lab guidance (§12.6) allows one replica.

**Secrets of the local TimescaleDB.** In compose the `timescaledb` service starts through a wrapper that exits with a
message, before the image's entrypoint, when `POSTGRES_PASSWORD` or `COLDCHAIN_DB_PASSWORD` is empty. The image refuses
an empty `POSTGRES_PASSWORD` only on an empty volume, and its init script (which creates the role `coldchain_app` from
`COLDCHAIN_DB_PASSWORD`) runs only once: a blank value would initialise the volume without the role, and every later
start would find the data directory, skip the init and report healthy without it.

**QA memory budget.** t3.large has 8 GiB, about 7.2 GiB allocatable after the system. Measured on the compose stack
(idle, `docker stats`): the four containers of the cold chain (ms-cold-chain, TimescaleDB, Kafka, Mosquitto) use
862 MiB. The sum of the Helm requests with ms-appointments and the cold chain enabled is 6272 Mi, against about
7.2 GiB allocatable: tight, but it fits at request level (this replaces the earlier estimate of about 6.6 GiB that
"likely does not fit"). The limits are overcommitted (their sum is above the node), so a load peak of several pods at
once could still evict one. Not measured: memory under load, and `kubectl top` on the QA node. Both stay open until
the QA node runs the stack. Moving PostgreSQL to RDS in QA (ADR-050) frees about 256 Mi.

## Consequences
- (+) Readings survive a broker or ingestor restart: no MQTT ack before Kafka ack, idempotent insert on replay.
- (+) Compression and continuous aggregates keep the 5-minute dashboards cheap.
- (-) Two database engines to back up: db-backup/restore must dump `coldchain_db` separately
  (`timescaledb_pre_restore` / `post_restore`, same extension version).
- (-) A single Kafka broker is a single point of failure in the lab; acceptable for a simulation.
- (-) No MQTT load balancer for real devices yet.
- (-) The ingestor is limited to one replica until each replica gets its own MQTT client id.
- (-) A poison record on `coldchain.readings` has no dead-letter topic (C-09); it is skipped and counted, and its
  payload is not kept anywhere.
- (-) Alerts bypass ms-notifications until it is wired.
- (-) All sensors share one broker account (see "Sensor accounts").
- (-) SensorSilent (RF-31) is not built.
- Out of scope: Debezium and `yawar.events.history`.

## As built (YAW-242, YAW-243)
What follows is what the code does. Where it differs from the text above, this section wins. Whatever the documents do
not give is marked ASSUMPTION.

### Ingestion as built
- **Payload.** A JSON object with exactly `ts` (ISO-8601 with offset, a string) and `temperature` (a number); unknown
  or duplicate fields, a string for a number and more than 512 bytes are refused. Plausible temperature: -80 to 60
  degrees (ASSUMPTION: the documents give none; it is a fault filter, not the fridge's range). Timestamp: at most 5
  minutes ahead of the clock (ASSUMPTION, sensor clock skew) and at most 7 days old on ingestion (the Kafka
  retention). The processor checks temperature and timestamp again, because anything can be written to the topic: a
  record more than 5 minutes ahead or older than 14 days is counted and skipped.
- **Natural key.** `(sensor_id, ts)` with `ts` at microsecond precision, `INSERT ... ON CONFLICT DO NOTHING`. A
  redelivery, a replay or a duplicate in the batch is stored once and reported once.
- **MQTT window.** Receive maximum is 10, not 100: Spring Integration subscribes from the Paho callback thread, and a
  backlog larger than the callback queue (10) blocks the thread that must read the SUBACK, so a reconnect with more than
  that in flight never recovers. At most 10 messages are in flight, the broker queues the rest.
- **Back-pressure when Kafka does not answer.** An MQTT 5 broker does not redeliver on the same connection, so merely
  returning without an acknowledgement would use up one of the 10 slots per failure and stall the ingestion for good
  after 10 failures, even after Kafka came back. The handler therefore keeps the message and retries the publish with a
  jittered back-off (0.5 s doubling to 10 s) until it succeeds, and acknowledges only then. It blocks the callback
  thread on purpose: that is the back-pressure. The wait is interruptible and ends at shutdown (the handler stops
  before the adapter), leaving the message unacknowledged for redelivery; a lost connection has the same outcome and
  the duplicate is absorbed by the key. The alternative, restarting the adapter after a back-off so that the broker
  redelivers, was rejected: it drops the connection and the in-flight messages on every attempt and depends on the
  broker redelivering in order. Proved with the real Kafka container frozen (docker pause) for 40 readings, no
  reconnection by anyone, every reading stored exactly once.
- **Where the readings wait, and for how long.** First in Mosquitto's persistent session, which holds at most 20000
  QoS 1 messages and expires after 1 hour (`session-expiry`; the broker caps it at 1 day). The no-loss window of a Kafka
  or ingestor outage is therefore the smaller of 1 hour and `20000 / readings per minute`: one fridge reporting every
  5 s (12 per minute) fills 20000 in about 27 hours, so the hour rules; 50 fridges in about 33 minutes; 100 in about 17
  minutes; 500 in about 3 minutes. Beyond that the broker drops new messages. Size the fleet against this number, or
  raise `max_queued_messages` (the 20 MiB bound is not the limit at about 250 bytes per message).
- **Observability of the stall.** Counter `coldchain.ingest.publish.retries`, gauge
  `coldchain.ingest.publish.stalled.seconds` (0 when flowing) and a `/health` contributor `ingest` that stays UP
  with `publishRetrying`. It is in neither the liveness nor the readiness group, deliberately: with Kafka down the REST
  API still answers and a restart would not help. Alert on the gauge.
- **Topic creation.** Spring's `KafkaAdmin` tries once at startup and with `fail-fast=false` gives up for good, while
  the broker has automatic creation off. A background initializer retries `createOrModifyTopics` with a capped back-off
  until the topic exists, and the consumer refreshes metadata every 30 s to find a topic created late. Tested against the
  real broker frozen while the initializer starts.
- **Poison records.** Deterministic errors (data integrity, illegal argument, invalid reading, date or arithmetic
  errors) split the batch in halves, each in its own transaction, until the record that cannot be processed is alone: it
  is counted (`coldchain.readings.rejected{stage=process,reason=POISON}`), logged without its payload and skipped, and
  the others are stored. Everything else (the database is down, a lock timeout) propagates, nothing is committed and
  the error handler retries the batch with a back-off of 1 s up to 30 s. The partition never blocks on a bad record.
- **Unknown sensors.** Readings of a sensor that is not a registered fridge are counted either way. The default is
  `DROP` (`COLDCHAIN_UNKNOWN_FRIDGE`); local compose sets `STORE` so that a simulator may start before its fridges are
  registered.

### Sensor accounts
The first draft said user and password per client. The build has two accounts, one for the ingestor and one shared by
every sensor and the simulator, and the shared one can publish for any fridge id (`+` in the ACL). This is a **lab
limitation**: anybody holding the sensor password can write readings for any fridge. Mitigations in place: the broker
is reachable only inside the cluster, the ingestor validates every payload, and readings of unregistered ids are
dropped by default. The production path is one account per sensor with the ACL `pattern write yawar/coldchain/%u/temp`
(the user name is the fridge id), which makes the broker refuse a sensor that writes to another fridge's topic; it is
not built because the fridge registration would have to create the broker account.

### Excursion rule as built
Both thresholds are measured on sensor time from the first out-of-range reading of a run (the first reading outside
`[tempMin, tempMax]`; the limits are in range).
- `alert-after`, default 0 s: the excursion opens and `ExcursionStarted` is published. HU-14 asks for the alert within 30
  s of the reading arriving, so the alert cannot wait for a sustained run: with 30 s sustained plus the pipeline the
  criterion would be missed by construction. A positive value filters flapping sensors.
- `allowed-time`, default 30 s (ASSUMPTION: RF-30 says "exceeds the allowed time" and no document gives it):
  `TemperatureExcursionDetected` is published once, at the first out-of-range reading at least that long after the
  start. It is the quarantine trigger. A sparse series can reach it only through an out-of-range reading, so a run
  that is out of range at 0 s and in range at 10 minutes, with nothing between, does not exceed it.
- The first reading back in range that is later than the start closes it (`ExcursionClosed`, with the duration, the
  extremes and `exceededAllowedTime`). A reading at or before the start never closes it: the window includes a
  lookback before the start, and an in-range reading from there used to produce a false close with a wrong end and
  duration after a backlog.
- There is no hysteresis: a fridge that flaps around its limit makes one excursion per run, each alerted and resolved,
  none exceeding the allowed time unless it lasts that long.
- **Nothing is dropped for being old.** An excursion found while the ingestion lagged is recorded and published with
  `detectedLate: true` when the reading that caused the transition was older than `late-after` (15 minutes, ASSUMPTION)
  when it was processed, with `detectedAt` (its clock) next to `startedAt` (sensor time). The first draft discarded such
  an excursion, which would have left ms-inventory without its quarantine (RF-30, HU-15; "alerts delayed, no loss",
  YAW-DOC-07 section 9.5). The flag only lets the alert be worded as late or suppressed.
- Evaluation reads the stored readings of the fridge, never counts arrivals, so duplicates and out-of-order delivery do
  not change the outcome. The window is `[oldest new - lookback, newest new + lookback]`, with the start clamped to at
  most `max-span` (1 h) before the newest new reading, so it is bounded above and below whatever the age: a reading
  three days late reads its own neighbourhood and never the recent run. In steady flow that is about 60 rows per
  fridge per batch (5 minutes at 5 s). Known limitations: readings that arrive out of order can start the excursion
  later than the real first out-of-range reading, because an open excursion keeps its start; and a historical
  excursion found while another is open for the same fridge is not recorded (one OPEN per fridge).
- Concurrency stays in the database: the partial unique index arbitrates the open, and exceeding and closing are
  conditional updates, so two consumers, a replay or a redelivery write one row and one outbox message per transition.
- **SensorSilent (RF-31) is not built.** An excursion whose sensor goes silent stays OPEN: no `ExcursionClosed` is
  invented for the silence.
- **Defaults of the fridge range (ASSUMPTION).** The documents name no numbers: red cells and whole blood 2 to 6,
  platelets 20 to 24, plasma -40 to -18 degrees, adjustable per fridge (HU-13).

### Alert path as built
n8n does not receive a webhook. The workflow `excursion-alerts` consumes the RabbitMQ quorum queue
`n8n.coldchain-alerts`, bound to `coldchain.excursion.started` and `coldchain.excursion.closed` (not to `detected`: that
is for ms-inventory). ms-cold-chain never calls n8n, so detection does not depend on it.
- **Acknowledgement.** Checked in the source of n8n 2.49.9 (RabbitMQ trigger): `executionFinishes` acknowledges even a
  failed execution, which would lose the alert; `executionFinishesSuccessfully` nacks it with requeue. The workflow uses
  the second, with one message at a time. A failed alert therefore comes back, immediately, up to the queue's
  `delivery-limit` of 5, and is then moved to `n8n.coldchain-alerts.dlq` for manual review. The limit and the
  dead-letter target are a broker **policy**, declared by `deploy/n8n/setup.mjs` and by the Helm chart's broker
  definitions with the same values; not queue arguments, because a queue that already exists with other arguments
  makes the declaration fail. A Telegram failure falls back to email; a failed email fails the execution.
- **Never twice, never lost, never RESOLVED then ALERT.** An alert is identified by excursion id and kind and is
  recorded only after the channel confirmed it. A closed event that arrives before its started event is alerted once,
  worded as already resolved, and a started event after it is dropped. A late-recorded excursion is worded as LATE; one
  whose start is more than a day old is history and is not paged.
- **Dedupe memory** is the workflow's static data (a week, 5000 entries), which n8n keeps in its database. Checked with
  real containers (RabbitMQ 4.2, n8n 2.49.9, Mailpit): after `docker restart` of n8n, whose start script re-imports and
  publishes the workflow, the same started event is still dropped and the closed one is sent; a failed channel ends in
  the dead-letter queue after 5 deliveries with the main queue empty. The static data lives in n8n's volume: wiping
  that volume forgets the memory, and a redelivery in that window can alert again (an alert twice, never none).

### Migrations
V1 base schema (fridge, hypertable `reading`, excursion with the partial unique index); V2 continuous aggregate
`reading_5min`; V3 fridge registration (label of at most 80 characters, creation time, idempotency key, one label per
location); V4 `excursion.exceeded_at` (the moment the allowed time was exceeded, which is also the guard that makes the
transition happen once); V5 (YAW-244) `fridge_last_reading` (see "Dashboard as built") and the index of excursions by
start time.

### Dashboard as built (YAW-244)
The documents list `GET/POST /fridges` and `GET /fridges/{id}/readings` only; the endpoints below are what the dashboard
needed and are a deviation from them. All are `GET`, role `logistics` in the gateway and in the service (the same
rule), and documented in `docs/openapi/ms-cold-chain.yaml`:

- `/api/v1/fridges?status&page&size`: the fridges with `status` (`IN_RANGE`, `EXCURSION`, `NO_DATA`), `silent`, the last
  reading and the open excursion; page size at most 50.
- `/api/v1/fridges/summary`: counts by status, open excursions and those started in the last 24 hours.
- `/api/v1/fridges/{id}`: the same item for one fridge.
- `/api/v1/fridges/{id}/excursions?from&to&status&page&size`: history, newest first; the default period is the last 30
  days, at most 366 days, size at most 50; a bad parameter is a 400 problem+json.

The status is derived in SQL: an open excursion wins (a fridge that went silent while warm stays `EXCURSION`); otherwise a
reading outside the inclusive range is `EXCURSION`; no reading, or a last reading older than
`COLDCHAIN_STALE_AFTER` (default 60 s, an assumption: RF-31 says "3 intervals"), is `NO_DATA`. `fridge_last_reading`
(one row per fridge) is written in the ingestion transaction and never moves back in time, so no dashboard query reads
the hypertable (a test holds an `ACCESS EXCLUSIVE` lock on `reading` and the dashboard still answers).

**Grafana data source (decision).** Two data sources, both provisioned from `deploy/grafana`: PostgreSQL
(`grafana-postgresql-datasource`, uid `yawar-coldchain-pg`) on `coldchain_db` as the read-only role `grafana_reader`,
and the Prometheus of otel-lgtm (uid `prometheus`). The status, the allowed range, the excursions and the temperatures
exist only in the database, so the panels about them need SQL; the ingestion counters (`coldchain.readings.*`,
`coldchain.ingest.*`) are runtime facts the service already exports, so they are read from Prometheus and nothing new is
exported. The role is created by an idempotent script, not by a Flyway migration (a migration cannot carry a password):
in compose a one-shot service after ms-cold-chain is healthy, in Kubernetes a post-install Job. It can read `fridge`,
`fridge_last_reading`, `excursion`, `reading` and `reading_5min` and nothing else, its sessions are read-only, a statement
ends after 10 s, at most 5 connections; the password comes from `GRAFANA_DB_PASSWORD` or the Secret
`coldchain-grafana-secrets`. Locally the dashboard has its own Grafana (profile `coldchain-grafana`, port 3001) so that the
otel-lgtm container of the default stack is not recreated; in Helm, `observability.coldChain.enabled` (off by default)
mounts it into the otel-lgtm Grafana and takes `grafana-postgresql-datasource` out of `disabledPlugins`.

### Ingestion capacity and its limits (YAW-242, YAW-244)
- **Design load (ASSUMPTION).** The documents give no number: RF-27 says only that a sensor reports "every n seconds".
  This ADR assumes 50 fridges reporting every 5 s, 10 readings/s, and tests 10 to 50 times that.
- **One reader.** The Paho callback thread takes a reading from Mosquitto, publishes it to Kafka and waits for the ack
  (`KafkaReadingStream` sends and waits for each reading), and only then acknowledges the MQTT message. That keeps the
  order of each fridge and gives at-least-once, and it makes the speed of the ingestor one reading per Kafka round trip.
  The Kafka client of this version waits `linger.ms` (default 5 ms since 4.0) before it sends a batch, and a batch of
  one waited the whole time: about 170 readings/s per replica, and the k6 run at 500/s lost readings. `linger.ms` is
  now 0 (`spring.kafka.producer.properties`): nothing else changes, the send is still synchronous and acknowledged.
- **Measured (2026-12-11, one replica, local compose, 50 fridges, 180 s per stage, one stage per run).** 100/s: 18049
  readings acknowledged to the sensor, 18049 stored. 250/s: 44919 and 44919. 500/s: 89161 and 89161. At none of them was
  there a backlog to drain after the stage, so the sustained rate of one replica is **at least about 490 readings/s**
  (the acknowledged rate of the last stage); the real ceiling was not reached, because the simulator itself began to fail
  publishes (0.0 % at 100/s, 0.3 % at 250/s, 1.0 % at 500/s: those readings were never acknowledged, so they are not
  lost, the sensor knows). Before the change no figure was measured, only the estimate of 170/s above.
- **Above the sustained rate.** The queue of the ingestor session in Mosquitto grows by (rate minus sustained rate)
  readings/s up to 20000 (`max_queued_messages`); after that the broker drops new messages and says so in its log. Those
  readings had already been acknowledged to the sensor (QoS 1 acknowledges the broker, not the store), so the loss is
  silent for the sensor. With the replica at 490/s and a 20000 buffer, a 1000/s burst fills it in about 40 s.
- **Detection of that loss.** (1) The gauge `coldchain.ingest.lag.seconds`: now minus the `ts` of the last reading that
  was read (readings from the future and more than 1 hour old are ignored), sampled in the ingestion service called by
  the MQTT handler; it climbs while the queue grows; it is on the dashboard (panel "Ingest lag (s)"). It is NaN
  until the first sample. "Alert above 30 s" is a SUGGESTED rule: nothing provisions it (no Prometheus or Grafana alert
  rule in this repository), so today the panel is read by a person. The gauge holds its last value when no reading
  arrives, and does not move for a reading more than 1 hour old, so it cannot show a stopped or hopelessly late ingestor
  by itself. Two signals cover that: for a Kafka that does not answer, the gauge `coldchain.ingest.publish.stalled.seconds`
  (panel "Ingest stalled (s)", with the counter `coldchain.ingest.publish.retries` and the `ingest` health contributor
  with `publishRetrying`); for readings that stop arriving or arrive far too late, the status of the fridges: a last
  reading older than `COLDCHAIN_STALE_AFTER` is `NO_DATA` and silent (panel "No data" and the silent count of the
  summary), and a fridge that was warm stays in `EXCURSION`.
  (2) In the log of Mosquitto the line `Outgoing messages are being dropped for client` (the Loki query is
  `{service_name="mosquitto"} |= "Outgoing messages are being dropped for client"`; the label depends on how the
  container logs are shipped): any occurrence is a loss and an alert on its own. (3) The counters `coldchain.ingest.publish.retries` and the gauge `coldchain.ingest.publish.stalled.seconds`
  for a Kafka that does not answer.
- **Follow-up (not built).** Publish to Kafka asynchronously with several readings in flight, and acknowledge the MQTT
  messages in order (PUBACK in the order of arrival, only when everything before it is acknowledged by Kafka). The order
  per fridge is kept by one Kafka key, the order of the PUBACKs by a small window; this lifts the ceiling to what Kafka
  and the database allow. Not done now: the measured rate is far above the design load.
- **"Fresh" and the clock of a sensor.** A reading up to 5 minutes ahead of the server is accepted (clock skew). The
  status is `NO_DATA` when the last reading is older than `COLDCHAIN_STALE_AFTER`; the age of a future reading is
  negative, so a sensor whose clock is 5 minutes fast still counts as fresh for up to `stale-after` plus 5 minutes after
  it stopped. The dashboard can show a fridge as alive a little after it died; not more than that.
- **V5 during a rolling update.** The migration `V5__fridge_last_reading` fills `fridge_last_reading` once, from the
  hypertable, when it runs. A pod of the previous version, still running during the update, stores readings without
  writing that table: until the next reading of each fridge is handled by a new pod, the last reading of that fridge in
  the dashboard can be older than the stored one (the row never moves back, so the next reading corrects it). To be exact
  after the update, run the same statement again (the insert with `ON CONFLICT (fridge_id) DO UPDATE ... WHERE ts <
  EXCLUDED.ts`) once the old pods are gone.

### Simulator as built
`coldchain-simulator` has a Dockerfile, so the image scripts build and push it and its ECR repository
`yawar/coldchain-simulator` is created by the Terraform module. It runs only where `YAWAR_ENV` is on an allowlist (dev,
local, test, ci; qa with `SIMULATOR_ALLOW_QA=true`); production, any other name and a typo are refused, and the chart
refuses to render it in production.

## Alternatives considered
- RDS PostgreSQL with pg_partman: rejected by ADR-024; RDS lacks the TimescaleDB extension.
- Three-broker Strimzi Kafka: does not fit the node memory.
- Ingestor writing directly to the database: breaks C-09 and loses the replayable log.
- Plain INSERT per reading: batch insert with `ON CONFLICT DO NOTHING` handles replays and volume.

## References
YAW-DOC-07 §7.3, §8.4, §12.6; C-09; ADR-024; ADR-050; Jira YAW-241..244.
