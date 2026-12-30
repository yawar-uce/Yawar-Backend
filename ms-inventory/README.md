# ms-inventory

Blood units and their lifecycle, FEFO reservations for the dispatch saga, aggregated stock and stock thresholds
(YAW-DOC-07 §7.3.3; RF-18…RF-23, RN-05, RN-06; HU-19…HU-22). Java 21, Spring Boot 4.1, hexagonal, PostgreSQL
(`inventory_db`), RabbitMQ through the `yawar-platform` outbox and inbox.

- REST contract: [`docs/openapi/ms-inventory.yaml`](../docs/openapi/ms-inventory.yaml) (the web client works from that
  file only). The running service serves the generated one at `/v3/api-docs`.
- Event contract: [below](#event-contract), and the same messages as AsyncAPI 3 in
  [`docs/asyncapi/ms-inventory.yaml`](../docs/asyncapi/ms-inventory.yaml). ms-distribution integrates with this
  service through it and nothing else.

## What it does

| Trigger | Effect |
|---|---|
| `appointments.donation.recorded` | one WHOLE_BLOOD unit in QUARANTINE, without a blood type, at the bank = the donation point |
| `POST /api/v1/units/{id}/release` (logistics) | QUARANTINE → AVAILABLE; the first release confirms the blood type and the fridge |
| `inventory.reserve` command | FEFO reservation, all or nothing → `inventory.units.reserved` or `inventory.reservation.rejected` |
| `inventory.release` / `inventory.dispatch` / `inventory.deliver` commands | RESERVED → AVAILABLE / IN_TRANSIT; IN_TRANSIT → DELIVERED |
| `coldchain.excursion.detected`, `coldchain.excursion.closed` (exceeded) | AVAILABLE and RESERVED units of that fridge → QUARANTINE (or DISCARDED, by configuration) |
| `PATCH /api/v1/units/{id}/state` (logistics) | quarantine, or discard with a mandatory reason |
| expiry job, every 15 min | QUARANTINE and AVAILABLE units past `expiresAt` → DISCARDED (EXPIRED) → `inventory.unit.expired` |
| reservation TTL job, every minute | a CONFIRMED reservation older than 30 min is released |
| any change of available stock | below the minimum of its blood type → `inventory.stock.critical`, once per shortage |

### Unit lifecycle

```
QUARANTINE ──▶ AVAILABLE ──▶ RESERVED ──▶ IN_TRANSIT ──▶ DELIVERED
    ▲              │  ▲          │
    └──────────────┘  └──────────┘        (RESERVED can also go back to QUARANTINE)
every status except DELIVERED and DISCARDED ──▶ DISCARDED
```

The table of transitions lives in `UnitStatus` and `BloodUnit` asks it before every change: an invalid transition is the
domain error `invalid-unit-transition` wherever it starts (REST → 409, command → `inventory.command.rejected`). Shelf life by
component, from collection: WHOLE_BLOOD 35 days, RBC 42, PLASMA 365, PLATELETS 5.

## Design principles

**Hexagonal + DDD.** `domain` (aggregates `BloodUnit`, `Reservation`, `StockThresholds`, value objects, the state
machine; no Spring, no JPA, enforced by `ArchitectureTest`) ← `application` (use cases and ports) ← `infrastructure`
(JPA and JDBC adapters, outbox, consumers, jobs, security) and `interfaces` (REST). Dependencies point inwards only.

**SOLID**

- *Single responsibility.* `UnitLifecycleService` moves units, `ReservationService` is the inventory side of the saga,
  `ThresholdService` owns the thresholds, `StockMonitor` decides when a stock is critical, `InventoryQueryService` only
  reads. Each has one reason to change.
- *Open/closed.* A new unit status or discard reason is an entry in `UnitStatus.next()` or `DiscardReason`; a new
  consumed event is a `case` in a consumer. No use case is rewritten.
- *Liskov.* Every adapter honours the contract of its port, including its failures (`StaleUnitVersionException`), so
  the unit tests run the use cases against in-memory or mocked ports and the integration tests against PostgreSQL with
  the same expectations.
- *Interface segregation.* Small ports by purpose: `BloodUnitRepository`, `ReservationRepository`, `StockRepository`,
  `InventoryEvents` (what happened, in domain words) and `InventoryQueries` (read side). No use case depends on a
  method it does not call.
- *Dependency inversion.* Use cases depend on those ports and on `Clock`; RabbitMQ, JPA and SQL are details behind
  them. The outbox is reached through `InventoryEvents`, never from a use case.

**KISS**

- One relational model, no cache and no read replica: stock is a `COUNT` over an indexed table, always consistent with
  the units.
- The database arbitrates concurrency (`FOR UPDATE SKIP LOCKED`, `@Version`, unique indexes, check constraints); there
  is no in-memory lock and no distributed lock service. Jobs use a PostgreSQL advisory lock instead of a new library and
  a new table.
- No synchronous call to another service, so there is no circuit breaker, retry or fallback to tune inside this
  service: a broker outage delays messages in the outbox, it never fails a request. (The API Gateway has the circuit
  breaker, bulkhead and time limit of the route.)
- Jobs work in bounded batches with one short transaction each.

## Concurrency

| Case | Mechanism |
|---|---|
| Two reservations at once (RN-05) | `SELECT … WHERE status='AVAILABLE' AND expires_at > now … ORDER BY expires_at, id LIMIT :q FOR UPDATE SKIP LOCKED`: each transaction locks different rows without waiting; fewer rows than asked → nothing changes, REJECTED |
| A unit changed behind a lock | `version` (`@Version`) on `blood_unit` and `reservation`: the save fails and the whole transaction rolls back |
| Two staff members edit one unit | `If-Match` with the ETag `"<version>"` → 412 `stale-unit`; missing → 428 |
| Same message twice | inbox of `yawar-platform` (`event_id`, consumer) in the handler's transaction; plus `UNIQUE (donation_id, component)` and commands idempotent by `reservationId` |
| Commands of one reservation in order | `inventory.commands` is a single-active-consumer quorum queue |
| Two replicas run a job | `pg_try_advisory_lock`: one runs, the other skips that tick (the ShedLock equivalent of this repository) |
| Stock alert twice | `stock_alert` row per (bank, blood type, component), raised once and cleared when the stock recovers |

## Event contract

Everything goes through RabbitMQ (C-02, C-09): events on the topic exchange **`yawar.events`** (routing key = event
type) and commands on the direct exchange **`yawar.commands`** (routing key = command name). Messages are JSON,
persistent, written by the transactional outbox in the same transaction as the change and published with publisher
confirms (retried until confirmed). Delivery is **at least once** and **unordered between aggregates**: deduplicate by
`eventId` and never rely on arrival order.

### Envelope

Every event and command is wrapped in the Yawar envelope of `yawar-platform`:

```json
{
  "eventId": "0d3a4b1e-6f0f-4c1b-9d0a-2b6f1c9e7a10",
  "eventType": "inventory.units.reserved",
  "aggregateId": "5f8e2c0a-91a4-4f7e-8f0b-6a4f1f2d3c55",
  "aggregateVersion": 0,
  "occurredAt": "2026-12-17T15:00:00Z",
  "schemaVersion": 1,
  "correlationId": "c1b7…",
  "causationId": "9a44…",
  "traceparent": "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01",
  "producer": "ms-inventory",
  "payload": { }
}
```

`traceparent` (W3C) and `correlationId` continue the trace of the request or message that caused the change, so one
trace covers the whole saga. Both also travel as AMQP headers (`traceparent`, `x-correlation-id`), and the AMQP
properties repeat the envelope: `message-id` = `eventId` (the **idempotency key** of the message), `type` =
`eventType`, `app-id` = `producer`. Payloads carry **identifiers only**: never a donor id, a name or any personal data (LOPDP). Changes are
additive; an incompatible change would be published as `schemaVersion: 2` next to the old one.

### Partition and ordering key

The key of every message is the envelope's **`aggregateId`**. It is the key of the Kafka topic
`yawar.events.history` (Debezium CDC of the outbox, C-09) and the value consumers use, with `aggregateVersion`, to
drop an older event of the same aggregate.

| Aggregate type | `aggregateId` | `aggregateVersion` | Events |
|---|---|---|---|
| `unit` | `unitId` | version of the unit | `inventory.unit.*` |
| `reservation` | `reservationId` | version of the reservation (0 when none is stored) | `inventory.units.reserved`, `inventory.reservation.*`, `inventory.dispatch.confirmed`, `inventory.units.delivered`, `inventory.command.rejected` |
| `stock` | `<bankId>:<bloodType>:<component>` | version of the alert | `inventory.stock.critical` |

### Published events (`yawar.events`)

| Routing key = `eventType` | When | Intended consumers |
|---|---|---|
| `inventory.unit.registered` | a donation produced a unit (QUARANTINE) | ms-traceability, ms-analytics |
| `inventory.unit.available` | a unit left quarantine | ms-analytics, ms-traceability |
| `inventory.unit.blocked` | a unit went (back) to QUARANTINE | ms-distribution, ms-traceability |
| `inventory.unit.discarded` | a unit was discarded by staff or by an excursion | ms-distribution, ms-traceability, ms-analytics |
| `inventory.unit.expired` | the expiry job discarded a unit | ms-analytics, ms-traceability |
| `inventory.units.reserved` | reservation **confirmed** | ms-distribution (saga reply) |
| `inventory.reservation.rejected` | reservation **failed** | ms-distribution (saga reply) |
| `inventory.reservation.released` | reservation released (asked, expired or a unit was blocked) | ms-distribution |
| `inventory.dispatch.confirmed` | the units of a reservation are IN_TRANSIT | ms-distribution (saga reply) |
| `inventory.units.delivered` | the units of a reservation are DELIVERED | ms-distribution, ms-traceability |
| `inventory.command.rejected` | a saga command broke a business rule; nothing changed | ms-distribution (saga reply) |
| `inventory.stock.critical` | available stock fell below its minimum ("stock low") | ms-campaigns, ms-notifications, ms-analytics |

Payloads (`bloodType`: `O_NEG O_POS A_NEG A_POS B_NEG B_POS AB_NEG AB_POS`; `component`: `WHOLE_BLOOD RBC PLASMA
PLATELETS`; instants in ISO-8601 UTC; a member marked *nullable* may be `null` or absent):

```jsonc
// inventory.unit.registered
{ "unitId": "…", "donationId": "…", "bankId": "…", "component": "WHOLE_BLOOD",
  "collectedAt": "2026-12-17T14:10:00Z", "expiresAt": "2027-01-21T14:10:00Z", "status": "QUARANTINE" }

// inventory.unit.available          fridgeId nullable
{ "unitId": "…", "donationId": "…", "bankId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD",
  "expiresAt": "2027-01-21T14:10:00Z", "fridgeId": "…" }

// inventory.unit.blocked            cause: COLD_CHAIN_EXCURSION | MANUAL
//                                   bloodType, fridgeId, excursionId, reservationId nullable
//                                   reservationId = the reservation the unit was taken from, if any
{ "unitId": "…", "bankId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD",
  "cause": "COLD_CHAIN_EXCURSION", "fridgeId": "…", "excursionId": "…", "reservationId": null }

// inventory.unit.discarded          reason: COLD_CHAIN_BREACH | DAMAGED | CONTAMINATED | FAILED_SCREENING | OTHER
//                                   bloodType, excursionId, reservationId nullable
{ "unitId": "…", "bankId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD",
  "reason": "DAMAGED", "excursionId": null, "reservationId": null }

// inventory.unit.expired            bloodType nullable (a unit that expired in quarantine, never typed)
{ "unitId": "…", "bankId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD",
  "expiresAt": "2026-12-17T14:10:00Z" }

// inventory.units.reserved          units in FEFO order, exactly `quantity` of them; fridgeId nullable
//                                   expiresAt = until when the units are held (30 min by default)
{ "reservationId": "…", "requestId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD", "quantity": 2,
  "expiresAt": "2026-12-17T15:30:00Z",
  "units": [ { "unitId": "…", "bankId": "…", "expiresAt": "2026-12-29T14:10:00Z", "fridgeId": "…" },
             { "unitId": "…", "bankId": "…", "expiresAt": "2027-01-03T09:00:00Z", "fridgeId": null } ] }

// inventory.reservation.rejected    reason: INSUFFICIENT_STOCK
{ "reservationId": "…", "requestId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD", "quantity": 2,
  "reason": "INSUFFICIENT_STOCK" }

// inventory.reservation.released    reason: REQUESTED | EXPIRED | UNIT_BLOCKED
//                                   unitIds = the units that went back to AVAILABLE
{ "reservationId": "…", "requestId": "…", "reason": "EXPIRED", "unitIds": ["…", "…"] }

// inventory.dispatch.confirmed and inventory.units.delivered
{ "reservationId": "…", "requestId": "…", "unitIds": ["…", "…"] }

// inventory.command.rejected        commandType: inventory.reserve | inventory.release | inventory.dispatch |
//                                   inventory.deliver
//                                   reason: RESERVATION_NOT_FOUND | INVALID_RESERVATION_STATE |
//                                   RELEASED_BEFORE_RESERVED | UNIT_NOT_ELIGIBLE
//                                   code: reservation-not-found | invalid-reservation-state |
//                                   released-before-reserved | invalid-unit-transition | unit-expired
//                                   requestId nullable (unknown reservation)
{ "commandType": "inventory.dispatch", "reservationId": "…", "requestId": "…",
  "reason": "INVALID_RESERVATION_STATE", "code": "invalid-reservation-state" }

// inventory.stock.critical          aggregateId "<bankId>:O_NEG:WHOLE_BLOOD"
{ "bankId": "…", "bloodType": "O_NEG", "component": "WHOLE_BLOOD", "available": 3, "minimum": 5 }
```

`inventory.stock.critical` is published when the available stock of a (bank, blood type, component) that has had
units goes below `minimum` and not again until it has recovered and fallen once more. The minimum is the most specific
threshold: bank and blood type, then blood type for every bank, then the default (`PUT /api/v1/thresholds`).

### Commands consumed (`yawar.commands`) — the contract for ms-distribution

Queue `inventory.commands` (quorum, single active consumer), bound with one routing key per command. Send them through
the outbox of the caller (`OutboxMessage.command(routingKey, …)` of `yawar-platform`), wrapped in the envelope with
`eventType` = the routing key and a fresh `eventId` per command.

| Routing key = `eventType` | Payload | Answer (event) | Refused with `inventory.command.rejected` when |
|---|---|---|---|
| `inventory.reserve` | `{ "reservationId", "requestId", "bankId"?, "bloodType", "component", "quantity" }` | `inventory.units.reserved` **or** `inventory.reservation.rejected` | its release had already arrived (`RELEASED_BEFORE_RESERVED`); a picked unit cannot be reserved (`UNIT_NOT_ELIGIBLE`: nothing is written, all or nothing) |
| `inventory.release` | `{ "reservationId" }` | `inventory.reservation.released` (reason `REQUESTED`) | the units already left (`INVALID_RESERVATION_STATE`); a unit of the reservation is not RESERVED (`UNIT_NOT_ELIGIBLE`) |
| `inventory.dispatch` | `{ "reservationId" }` | `inventory.dispatch.confirmed` | unknown reservation (`RESERVATION_NOT_FOUND`); rejected or released (`INVALID_RESERVATION_STATE`); a unit cannot leave (`UNIT_NOT_ELIGIBLE`) |
| `inventory.deliver` | `{ "reservationId" }` | `inventory.units.delivered` | unknown reservation (`RESERVATION_NOT_FOUND`); not dispatched (`INVALID_RESERVATION_STATE`); a unit did not leave (`UNIT_NOT_ELIGIBLE`) |

```json
{ "reservationId": "5f8e2c0a-91a4-4f7e-8f0b-6a4f1f2d3c55", "requestId": "a7c1…", "bankId": null,
  "bloodType": "O_NEG", "component": "WHOLE_BLOOD", "quantity": 2 }
```

Rules:

- **`reservationId` is chosen by ms-distribution** (a UUID per saga step) and is the idempotency key of every command.
  `requestId` is the hospital request; it comes back in every reply. `quantity` is 1 to 50. `bankId` is optional:
  omitted or `null` = units of any bank.
- **Reserve is FEFO and all or nothing**: the `quantity` available units of that blood type and component that expire
  first (not expired, not in quarantine), or none. Two concurrent reserves never share a unit. Not enough units is the
  normal `inventory.reservation.rejected` answer, not an error; units that another reserve holds at that instant count
  as taken, so the saga may ask again with a **new** `reservationId`.
- **A repeated command changes nothing and publishes nothing**: the reply of the first delivery stands. A reserve with
  a `reservationId` already decided keeps that decision even if the payload differs.
- **Time to live**: a confirmed reservation that is not dispatched before `expiresAt` (30 min, RN-05) is released by
  this service: `inventory.reservation.released` with reason `EXPIRED`.
- **A unit of a confirmed reservation is quarantined or discarded** (excursion or staff): the whole reservation is
  released (`UNIT_BLOCKED`), its other units go back to AVAILABLE, and the saga must reserve again.
- **Release** of a CONFIRMED reservation frees its units; of a REJECTED or RELEASED one it does nothing. A release for
  a `reservationId` never seen is remembered: a reserve that arrives later with that id holds no units and is refused
  with `inventory.command.rejected` (`RELEASED_BEFORE_RESERVED`), so a saga that gave up never holds stock.
- **Order**: `inventory.dispatch` needs a CONFIRMED reservation and `inventory.deliver` a DISPATCHED one; both are
  idempotent once done.
- **A command that breaks a business rule is answered, never dropped**: nothing changes and
  `inventory.command.rejected { commandType, reservationId, requestId, reason, code }` is written to the outbox in the
  transaction that consumes the command, so the saga compensates at once (see [Rejection codes](#rejection-codes)). Switch on
  `reason`; `code` is the error code of the rule that failed. The same command sent again with a new `eventId` is
  rejected again; a redelivery of the same `eventId` is dropped by the inbox.
- **The dead-letter queue `inventory.commands.dlq` is only for what no answer can fix**: a payload that breaks this
  contract (missing or malformed member, unknown blood type, `quantity` out of range), at once; and a technical failure
  that survives the retries (30 s apart, 5 attempts).

### Rejection codes

Every `code` of `inventory.command.rejected`, the commands it answers and what ms-distribution is expected to do.
In every case nothing changed in ms-inventory. `RejectionCodesContractTest` keeps this table and the AsyncAPI contract
equal to the code, and `CommandRejectionMatrixIT` proves each cell against RabbitMQ and PostgreSQL.

| Code | Reason | Commands | Cause | Compensation expected from ms-distribution |
|---|---|---|---|---|
| `released-before-reserved` | `RELEASED_BEFORE_RESERVED` | `inventory.reserve` | The release of the same `reservationId` arrived before its reserve: the saga had already given up. | None in inventory: no unit is held. Close the saga as cancelled; to try again, reserve with a new `reservationId`. |
| `unit-expired` | `UNIT_NOT_ELIGIBLE` | `inventory.reserve`, `inventory.dispatch` | A unit that was picked (reserve) or is held (dispatch) is past its expiry. | Reserve: nothing is held; reserve again with a new `reservationId`. Dispatch: the units are still held; send `inventory.release` for the reservation (harmless when it is already released or rejected), then reserve again with a new `reservationId` or fail the request. |
| `invalid-unit-transition` | `UNIT_NOT_ELIGIBLE` | `inventory.reserve`, `inventory.release`, `inventory.dispatch`, `inventory.deliver` | A unit is not in the status the command needs: not AVAILABLE (reserve), not RESERVED (release, dispatch) or not IN_TRANSIT (deliver). | Reserve: nothing is held; reserve again with a new `reservationId`. Dispatch: send `inventory.release` for the reservation (harmless when it is already released or rejected) and reserve again. Release or deliver: nothing changed and a retry will not help; stop the saga and raise it for staff. |
| `reservation-not-found` | `RESERVATION_NOT_FOUND` | `inventory.dispatch`, `inventory.deliver` | The command names a reservation this service never stored. | None in inventory: nothing is held and no release is needed. Fail the step and start again from a reserve with a new `reservationId`. |
| `invalid-reservation-state` | `INVALID_RESERVATION_STATE` | `inventory.release`, `inventory.dispatch`, `inventory.deliver` | The reservation is not in the state the command needs: already DISPATCHED or DELIVERED (release); REJECTED, RELEASED or short of units (dispatch); not DISPATCHED (deliver). | Release: the units already left, so the reservation cannot be undone; go on to the delivery. Dispatch: send `inventory.release` for the reservation (harmless when it is already released or rejected), then reserve again with a new `reservationId` or fail the request. Deliver: send `inventory.dispatch` first when the reservation is CONFIRMED; otherwise fail the request. |

Not enough stock is not in this table: it is the normal answer `inventory.reservation.rejected`
(`INSUFFICIENT_STOCK`) of a reserve. A message that breaks the contract of the command, or a technical failure that
survives the retries, gets no answer and goes to `inventory.commands.dlq`.

### Events consumed (`yawar.events`)

Queue `inventory.events` (quorum; `inventory.events.retry` 30 s; `inventory.events.dlq` after 5 attempts).

| Routing key | Producer | Members read | Effect |
|---|---|---|---|
| `appointments.donation.recorded` | ms-appointments | `donationId`, `donorId`, `pointId`, `donatedAt` | one unit per donation (`UNIQUE (donation_id, component)`), WHOLE_BLOOD, QUARANTINE, `bankId = pointId`, no blood type → `inventory.unit.registered` |
| `coldchain.excursion.detected` | ms-cold-chain | `excursionId`, `fridgeId` | the AVAILABLE and RESERVED units with that `fridgeId` → QUARANTINE (`inventory.unit.blocked`) or, with `INVENTORY_COLD_CHAIN_ACTION=DISCARD`, DISCARDED (`inventory.unit.discarded`, reason `COLD_CHAIN_BREACH`) |
| `coldchain.excursion.closed` | ms-cold-chain | `excursionId`, `fridgeId`, `exceededAllowedTime` | the same when `exceededAllowedTime` is true (covers a lost `detected`); otherwise nothing |

`donorId` is stored for traceability and never leaves this service: no REST response and no event carries it.

## REST API

Through the API Gateway, same paths (no prefix stripped). Full contract with schemas and error codes:
[`docs/openapi/ms-inventory.yaml`](../docs/openapi/ms-inventory.yaml).

| Method and path | Roles |
|---|---|
| `GET /api/v1/stock?bankId&bloodType&component` | hospital, logistics, administrator, auditor, agent |
| `GET /api/v1/stock/summary?bankId` | logistics, administrator, auditor |
| `GET /api/v1/units?bloodType&component&status&bankId&expiringWithinDays&page&size` | logistics, administrator, auditor |
| `GET /api/v1/units/{id}` | logistics, administrator, auditor |
| `GET /api/v1/units/{id}/history?page&size` | logistics, administrator, auditor |
| `PATCH /api/v1/units/{id}/state` (`If-Match`) | logistics |
| `POST /api/v1/units/{id}/release` (`If-Match`) | logistics |
| `GET /api/v1/thresholds` | logistics, administrator, auditor |
| `PUT /api/v1/thresholds` (`If-Match`) | administrator |

- **`GET /stock`**: every line has `critical` (available below the minimum of its bank and blood type). A stock that
  ran out is listed with `available` 0, `critical` true and `earliestExpiry` null while its minimum is above 0; the
  stocks looked at are the ones the stock monitor knows (a typed unit in QUARANTINE, AVAILABLE or RESERVED, or a raised
  alert).
- **`GET /units/{id}/history`**: one entry per change of state, oldest first (`from`, `to`, `reason`, `note`,
  `excursionId`, `actor`, `at`). `reason` is the discard reason, or `COLD_CHAIN_EXCURSION` / `MANUAL` when a unit goes
  back to QUARANTINE; `actor` is the user id of the staff member or `system`, never a name.

Errors are RFC 7807 (`application/problem+json`); `type` is `https://yawar.ec/problems/<ERROR_CODE>`.

## Configuration

Environment variables only; nothing secret has a default and nothing secret is in the repository.

| Variable | Default | Purpose |
|---|---|---|
| `INVENTORY_DB_HOST`, `INVENTORY_DB_PORT`, `INVENTORY_DB_NAME` | `localhost`, `5432`, `inventory_db` | PostgreSQL (the RDS endpoint in qa and production) |
| `INVENTORY_DB_USER`, `INVENTORY_DB_PASSWORD` | `inventory_app`, *(none)* | role of this service; it owns the database and Flyway runs with it |
| `INVENTORY_DB_SSLMODE` | `prefer` | `require` on RDS (set by the Helm chart from `global.database.sslMode`), `disable` in compose |
| `INVENTORY_DB_POOL_SIZE` | `8` | HikariCP maximum per replica (a small RDS instance; never above 10) |
| `INVENTORY_DB_URL` | built from the parts | optional full JDBC URL override |
| `INVENTORY_RESERVATION_TTL` | `30m` | how long a confirmed reservation holds its units |
| `INVENTORY_COLD_CHAIN_ACTION` | `QUARANTINE` | `QUARANTINE` or `DISCARD` for the units of a fridge in excursion |
| `RABBITMQ_HOST`, `_PORT`, `_USER`, `_PASSWORD`, `_VHOST` | local broker, vhost `yawar-dev` | broker |
| `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_JWK_SET_URI` | local realm `yawar-dev` | token validation |
| `CONFIG_SERVER_URL`, `_USER`, `_PASSWORD`, `EUREKA_HOST`, `_USER`, `_PASSWORD` | local | Config Server and Eureka |
| `OTEL_EXPORTER_OTLP_ENDPOINT`, `TRACING_SAMPLING` | `http://localhost:4318`, `1.0` | OpenTelemetry traces and metrics |

Other settings (`yawar.inventory.*` in `application.yml`, overridable from the Config Server): the expiry cron and
batch size, the reservation sweep cron and the "about to expire" window of the summary (7 days). The **stock
thresholds are data, not configuration**: an administrator changes them with `PUT /api/v1/thresholds` (default
minimum 5 until then).

Observability: JSON logs with `traceId` and `spanId`, traces and metrics over OTLP, `traceparent` propagated in HTTP
and in the message envelope. Probes: `/health/live`, `/health/ready` (the database; not
RabbitMQ: the outbox keeps the events while it is down, ADR-048).

## Database

`inventory_db`, one database and one owner role per service inside the PostgreSQL instance of the environment
(RD-01): the local container (`deploy/local`, which stands in for RDS), the in-cluster PostgreSQL, or RDS
(`deploy/helm/yawar`, Job `rds-bootstrap`; login from the Secret `ms-inventory-secrets`). Flyway
(`src/main/resources/db/migration`) runs at startup with the role of the service: tables `blood_unit`, `reservation`,
`stock_alert`, `threshold_config`, `stock_threshold`, `unit_status_history` (V2: one row per change of state of a
unit, written with the unit in the same transaction; `actor` is the user id of the staff member or `system`; V3: the
reason of a quarantine, `COLD_CHAIN_EXCURSION` or `MANUAL`, and the `excursion_id` that caused the change), plus
`outbox` and `inbox` of `yawar-platform`.

## Run and build

```bash
# local stack: platform + this service (set INVENTORY_DB_PASSWORD in deploy/local/.env first)
make up PROFILE=platform && make up PROFILE=inventory

./mvnw -pl ms-inventory -am -DskipTests package      # build
make test S=ms-inventory                             # unit tests
make test-it S=ms-inventory                          # integration tests (Testcontainers: PostgreSQL, RabbitMQ)
make contract S=ms-inventory                         # served OpenAPI against docs/openapi/ms-inventory.yaml
make coverage S=ms-inventory                         # everything + the 70 % JaCoCo gate
```

Tests: unit (`domain`, `application`, adapters without Spring), integration (`*IT`: FEFO, concurrency of
reservations, expiry and TTL jobs, idempotent consumers and rejected commands, REST with MockMvc 2xx/4xx/403, security matrix, OpenAPI
contract), architecture rules (`ArchitectureTest`), k6 (`load-tests/inventory-load.js`) and end to end
(`e2e-tests`, `InventoryAccessE2E`).
