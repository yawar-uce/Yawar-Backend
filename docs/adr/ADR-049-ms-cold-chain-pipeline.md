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
documented, user and password per client, reachable only inside the cluster), then the ms-cold-chain ingestor (shared
subscription; the MQTT ack is sent only after the Kafka ack), then Kafka topic `coldchain.readings` (key `fridgeId`, 6
partitions, 7 days retention, idempotent producer, acks=all), then consumer group `coldchain-processor`.

**Storage** (`coldchain_db`, migrations V1 and V2 of ms-cold-chain): hypertable `reading(sensor_id, ts, temperature)`,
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

**Excursion.** A temperature outside the range for longer than `coldchain.excursion.min-duration` (configurable) opens
an excursion and publishes `TemperatureExcursionDetected` (`coldchain.excursion.detected`). Returning into range closes
it with its duration and publishes `ExcursionClosed` (`coldchain.excursion.closed`). Row and outbox are written in the
same transaction. The names follow the YAW-DOC; Jira says `TemperatureExcursion` and `TemperatureRecovered`
(recorded deviation).

**Alerts.** n8n binds queue `n8n.coldchain-alerts` and sends Telegram, or email as fallback. The payload is `fridgeId`,
`label`, `temperature`, `startedAt`; no personal data. This is interim: the documents route alerts through
ms-notifications.

**API** (JWT, role logistics only for now; a donor gets 403, at the API Gateway and again in the service):
`GET /api/v1/fridges` (last temperature, status, open excursion), `POST /api/v1/fridges`,
`GET /api/v1/fridges/{id}/readings?from&to`. Jira says `/units`; `/fridges` is used because it is the documented
name and "unit" is ms-inventory's blood unit (recorded deviation). The API Gateway route is as built
`Path=/api/v1/fridges/**` to `lb://ms-cold-chain`, not `/api/v1/cold-chain` as the Jira text says (second recorded
deviation): the gateway keeps the path unchanged, like for the other services. Other roles (hospital, auditor,
administrator) are added when a story needs them. The controllers arrive with YAW-242 and YAW-244; YAW-241 delivers
the security matchers and the route.

**Readiness.** `/health/ready` includes the database and RabbitMQ (the outbox relay), not Kafka and not the MQTT
broker. YAW-DOC-07 §9.5 says that with Kafka down the ingestor stops acknowledging MQTT: the persistent session keeps
the readings at the broker, while the REST API still answers from the database. If readiness depended on Kafka or
Mosquitto, the pod would leave the Service and every query would fail for a fault that only affects ingestion.

**MQTT client.** MQTT 5 over Eclipse Paho: persistent session (`cleanStart=false`, session expiry 1 h), shared
subscription `$share/coldchain-ingestors/yawar/coldchain/+/temp`, QoS 1, manual acknowledgement after the Kafka
publish, receive maximum 100 as the backpressure window, automatic reconnection. The client id is fixed
(`ms-cold-chain-ingestor`), because the persistent session belongs to the id and a restarted pod must get back its
queued messages. Consequence: **one replica**. Two pods with the same id make the broker disconnect one of them
forever; multi-replica needs one client id per replica (for example the StatefulSet ordinal), and the shared
subscription then splits the load. Mosquitto has two accounts built from environment variables at start: the ingestor
can read `yawar/coldchain/+/temp` (and `$SYS/broker/uptime` for the probe) and the sensors can only write it; anything
else is denied, anonymous access is off, and the broker bounds an offline session (20000 messages, 20 MiB).

**Kafka client.** The application declares the topic `coldchain.readings` (6 partitions, 7 days, replication 1 in
the lab) and `KafkaAdmin` creates it at startup; the broker has automatic creation off. The producer is idempotent with
`acks=all` and a bounded block time, so a broker outage fails the publish fast and the MQTT message stays
unacknowledged. The consumer commits offsets manually after processing (at-least-once, duplicates absorbed by the
`ON CONFLICT DO NOTHING` insert) and retries a failing record without end, with a back-off from 1 s up to 30 s, so
the partition waits instead of losing readings (Kafka keeps 7 days). A record that can never succeed (no fridge id as
key) is skipped. There is **no dead-letter topic**: C-09 allows no Kafka topic other than `coldchain.readings` and
`yawar.events.history`, so a poison record is logged and skipped instead of parked.

**Grafana.** A PostgreSQL datasource with a read-only role on `reading_5min`, `excursion` and `fridge`; this needs
`grafana-postgresql-datasource` removed from `disabledPlugins`.

**Simulator.** A separate deployable `coldchain-simulator/`, plain Java 21 with Paho, 64-128 MiB, configurable number
of units and drift, forced excursion through an environment variable.

**Placement.** `coldchain_db` stays on an in-cluster TimescaleDB (StatefulSet, pinned pg16 image, EBS gp3). RDS has
no TimescaleDB extension, and ADR-024 already rejected RDS with pg_partman, which would lose compression and
continuous aggregates and leave partitions to the application. Kafka is a single KRaft broker (replication 1, heap
about 256 MiB), not a three-broker Strimzi cluster; the lab guidance (§12.6) allows one replica.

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
- (-) A poison record on `coldchain.readings` has no dead-letter topic (C-09); it is skipped and logged.
- (-) Alerts bypass ms-notifications until it is wired.
- Out of scope: Debezium and `yawar.events.history`.

## Alternatives considered
- RDS PostgreSQL with pg_partman: rejected by ADR-024; RDS lacks the TimescaleDB extension.
- Three-broker Strimzi Kafka: does not fit the node memory.
- Ingestor writing directly to the database: breaks C-09 and loses the replayable log.
- Plain INSERT per reading: batch insert with `ON CONFLICT DO NOTHING` handles replays and volume.

## References
YAW-DOC-07 §7.3, §8.4, §12.6; C-09; ADR-024; ADR-050; Jira YAW-241..244.
