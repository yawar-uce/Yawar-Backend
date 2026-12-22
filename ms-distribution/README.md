# ms-distribution

Blood requests of the hospitals and the dispatch saga: it asks ms-inventory to reserve, release, dispatch and deliver the
units of each request (YAW-DOC-07 §7.3.4; RF-25; HU-21). Java 21, Spring Boot 4.1, hexagonal, PostgreSQL (`distribution_db`), RabbitMQ
through the `yawar-platform` outbox and inbox. Decisions: [ADR-053](../docs/adr/ADR-053-ms-distribution-saga.md).

- REST contract: [`docs/openapi/ms-distribution.yaml`](../docs/openapi/ms-distribution.yaml) (the web client works from
  that file only). The running service serves the generated one at `/v3/api-docs`.
- Messages: [`docs/asyncapi/ms-distribution.yaml`](../docs/asyncapi/ms-distribution.yaml). The other side of every message
  is ms-inventory, whose contract rules: [its README](../ms-inventory/README.md#event-contract).

## The request

```
             ┌─────────────── units lost, new reservation ──────────────┐
             ▼                                                          │
create ──▶ PENDING ──▶ RESERVED ──▶ DISPATCHED ──▶ DELIVERED            │
             │  │         │  │          │                               │
             │  │         │  └──────────┼───────────────────────────────┘
             │  └─────────┴──▶ CANCELLED (hospital) · REJECTED (no stock, no answer in time)
             └────────────────▶ FAILED (attempts used up, nobody attended it, or staff must look at it)
```

A request keeps its status while a step is being answered; `pendingStep` (`RESERVE`, `DISPATCH`, `DELIVER`) says which
one. Every change of status leaves a row in the history (`from`, `to`, `reason`, `actor`, `at`), written in the same
transaction. The allowed changes live in `RequestStatus.next()`.

## The saga

No service calls another (C-02): ms-distribution writes a command to its outbox in the transaction of the change, and
reacts to the events of ms-inventory. Only the current `reservationId` of a request is listened to; an answer about an
older one, or one that is no longer expected, changes nothing. The saga is **orchestrated by ms-distribution**: it keeps
the state, decides the next step and sends the commands; ms-inventory only answers.

| Received | Transition | Command sent |
|---|---|---|
| `POST /requests` | → PENDING | none yet: it waits its turn ([dispatcher](#priority-dispatcher)) |
| its turn comes | PENDING, step RESERVE, new `reservationId` | `inventory.reserve` |
| `inventory.units.reserved` | PENDING → RESERVED | none |
| `inventory.reservation.rejected` | PENDING → REJECTED (`INSUFFICIENT_STOCK`) | none |
| `POST …/dispatch` (logistics) | RESERVED, step DISPATCH | `inventory.dispatch` |
| `inventory.dispatch.confirmed` | RESERVED → DISPATCHED | none |
| `POST …/deliver` (logistics) | DISPATCHED, step DELIVER | `inventory.deliver` |
| `inventory.units.delivered` | DISPATCHED → DELIVERED | none |
| `POST …/cancel` (hospital) | PENDING or RESERVED → CANCELLED | `inventory.release`, unless nothing was asked for yet |
| `inventory.unit.blocked`, `inventory.unit.discarded` of a reserved unit | RESERVED → PENDING *(1)* | `inventory.release`, then `inventory.reserve` with a new id |
| `inventory.reservation.released`, reason `EXPIRED` or `UNIT_BLOCKED` | RESERVED → PENDING *(1)* | `inventory.reserve` with a new id |
| `inventory.reservation.released`, reason `REQUESTED` | none: the answer to our own release | none |
| no answer to RESERVE or DISPATCH in time | → REJECTED (`SAGA_TIMEOUT`) | `inventory.release` |
| no answer to DELIVER in time | stays DISPATCHED; logistics can confirm again | none |

*(1)* FAILED instead when the request already used its attempts (`DISTRIBUTION_MAX_ATTEMPTS`, 3 reservations). A
reservation that expired does not count.

### Expiry of a reservation

ms-inventory holds a reservation for 30 minutes. If logistics does not dispatch in that time, the request goes back to
PENDING (`RESERVATION_EXPIRED`) and is reserved again. Nobody failed, so the attempt is given back: only real failures
bring a request to FAILED. The same holds when the refusal of a dispatch (`invalid-reservation-state`) arrives before the
event and `reservedUntil` has passed.

The renewals have a limit. The expiries **in a row** are counted apart from the attempts; at `DISTRIBUTION_MAX_EXPIRIES` (4,
about two hours) the request is FAILED with `RESERVATION_ABANDONED`, `inventory.release` is sent and RequestFailed is
published. A dispatch by logistics, or a failure of another kind, starts the count again. The release is a safeguard:
ms-inventory already freed the units when the reservation expired, and a release of a released reservation changes nothing.

`reservationExpiringSoon` in every answer is `true` when the request is RESERVED and has less than 5 minutes left. It is
computed when the request is read: it does not change the version or the ETag.

### Compensation of `inventory.command.rejected`

The table "Rejection codes" of ms-inventory, code by code (`SagaCompensationTest`, and `SagaCompensationIT` through
RabbitMQ):

| Command refused | `code` | Transition | Command sent |
|---|---|---|---|
| `inventory.reserve` | `released-before-reserved` | PENDING → CANCELLED | none |
| `inventory.reserve` | `unit-expired`, `invalid-unit-transition` | stays PENDING *(1)* | `inventory.reserve` with a new id |
| `inventory.dispatch` | `unit-expired`, `invalid-unit-transition`, `invalid-reservation-state` | RESERVED → PENDING *(1)* | `inventory.release`, then `inventory.reserve` with a new id |
| `inventory.dispatch` | `reservation-not-found` | RESERVED → PENDING *(1)* | `inventory.reserve` with a new id |
| `inventory.deliver` | `invalid-unit-transition`, `invalid-reservation-state` | DISPATCHED → FAILED | none: staff |
| `inventory.deliver` | `reservation-not-found` | DISPATCHED → PENDING *(1)* | `inventory.reserve` with a new id |
| `inventory.release` | `invalid-reservation-state` | CANCELLED or REJECTED → DISPATCHED (`UNITS_ALREADY_LEFT`) | none: it goes on to the delivery |
| `inventory.release` | `invalid-unit-transition` | CANCELLED or REJECTED → FAILED | none: staff |

- For `inventory.deliver` with `invalid-reservation-state`, ms-inventory suggests sending the dispatch first when the
  reservation is still CONFIRMED. That cannot happen here: a request is DISPATCHED only after
  `inventory.dispatch.confirmed`. So it is FAILED.
- A `code` that is not in the table goes to `distribution.inventory-events.dlq`; the timeout closes the request.
- FAILED requests are in the list of logistics: `GET /api/v1/requests?status=FAILED`.

### Timeout

A step without answer is given up after `DISTRIBUTION_SAGA_TIMEOUT` (5 min). The time counts from when the command **left
the outbox** (`outbox.published_at`), not from when the request was created: neither the wait for a turn nor a broker that
is down uses it up. `SagaTimeoutJob` looks every 30 s, on one replica (PostgreSQL advisory lock) and with
`FOR UPDATE SKIP LOCKED`. If the units of a dispatch had left after all, the late confirmation (or the refused release)
brings the request back as DISPATCHED, so nobody loses sight of them.

## Priority dispatcher

The queue `inventory.commands` is FIFO, so priority is decided before a command is sent. `PriorityDispatcher` takes the
waiting requests in this order: EMERGENCY, URGENT, ROUTINE and, inside each one, the oldest first.

- **Aging**: every `DISTRIBUTION_AGING_STEP` (15 min) of waiting counts as one level more, so a ROUTINE request always gets
  its turn.
- **In flight**: at most `DISTRIBUTION_MAX_IN_FLIGHT` (5) reservations without an answer. What is already in the queue of
  ms-inventory cannot be overtaken, so a larger number makes an EMERGENCY wait longer.
- **One instance at a time** (advisory lock), and each request is taken with `FOR UPDATE SKIP LOCKED`.
- **Interval**: `DISTRIBUTION_DISPATCHER_INTERVAL` (500 ms).

Measured by `EmergencyWaitIT` (60 ROUTINE requests ahead, 3 in flight, 100 ms per command in ms-inventory): five
EMERGENCY requests were reserved **714, 467, 501, 506 and 501 ms** after they were created.

Discarded: the priority queue of RabbitMQ (`x-max-priority`). The queue belongs to ms-inventory, which needs it as a quorum
queue with a single active consumer; changing it is not a decision of this service.

## Events it publishes

On `yawar.events`, through the outbox, in the transaction of the change. `aggregateId` is the request and
`aggregateVersion` its version, the one of the ETag.

| Event | Routing key | When | Besides the request data |
|---|---|---|---|
| RequestCreated | `distribution.request.created` | a new request; a repeated create publishes nothing | |
| RequestReserved | `distribution.request.reserved` | → RESERVED | `reservationId`, `reservedUntil`, `unitIds` |
| RequestDispatched | `distribution.request.dispatched` | → DISPATCHED | `reservationId`, `unitIds`, `reason` |
| RequestDelivered | `distribution.request.delivered` | → DELIVERED | `reservationId`, `unitIds` |
| RequestRejected | `distribution.request.rejected` | → REJECTED | `reservationId`, `reason` |
| RequestCancelled | `distribution.request.cancelled` | → CANCELLED | `reservationId`, `reason` |
| RequestFailed | `distribution.request.failed` | → FAILED | `reservationId`, `reason` |

- Request data: `requestId`, `hospitalCode`, `bloodType`, `component`, `quantity`, `priority`. Never the person who acted.
- Going back to PENDING is not published, so RequestReserved can come more than once for a request, each time with another
  `reservationId`. Consumers deduplicate it by (`requestId`, `reservationId`).
- With `reason` `UNITS_ALREADY_LEFT`, `unitIds` can be empty: the units are in the `inventory.dispatch.confirmed` of the
  same `reservationId`.
- `RequestEventsContractIT` checks each message, as a subscriber gets it, against the AsyncAPI file.

## Which hospital

The hospital of a user is the claim **`site`** of the access token, stored and returned as `hospitalCode` (text, e.g.
`quito-hcam`) exactly as it comes. Keycloak fills the claim from the
attribute `physicalDeliveryOfficeName` of the Active Directory ([deploy/ad](../deploy/ad/README.md)). YAW-257 will use the
same criterion.

- It is read only for the role `hospital`. The staff also has a `site`; it does not limit what they see.
- Without the claim: 403 `hospital-site-missing`. Not lowercase letters, digits and single hyphens: 403
  `hospital-site-invalid`; it is not corrected, so two spellings cannot split a hospital.
- A hospital cannot choose another one: a `hospitalCode` in the body that is not its own answers 403 `hospital-not-allowed`.
- **Logistics on behalf of a hospital** (RF-25): the role `logistics` must send `hospitalCode` in the body of the create, in
  the format of `site` (400 `invalid-request` otherwise). The request belongs to that hospital, and the first entry of its
  history keeps who registered it (`actor`).
- A request of another hospital answers 404 `request-not-found`, like one that does not exist.

**Limitation.** Only accounts of the Active Directory have a `site`. A hospital account created by hand in Keycloak gets 403
`hospital-site-missing` until an administrator gives it that attribute. Renaming a site in the Active Directory separates the
hospital from its earlier requests.

**Known hospitals (temporary).** What logistics names must be in `yawar.distribution.hospitals` (`DISTRIBUTION_HOSPITALS`, by
default `quito-hcam,guayaquil-htmc`, the sites of the hospital users in [deploy/ad](../deploy/ad/README.md)). Another code
answers 400 `invalid-request` with `fields: ["hospitalCode"]` and `code: "unknown-hospital"`. The `site` of a hospital user is
not checked against the list: it comes from the directory, nobody types it. **The catalogue of hospitals replaces this list
when RF-24 exists**: it only has to implement the port `KnownHospitals`.

## REST API

| Method and path | Roles | Answer |
|---|---|---|
| `POST /api/v1/requests` (`Idempotency-Key`) | hospital (for itself), logistics (with `hospitalCode`) | 202 |
| `GET /api/v1/requests?status&priority&page&size` | hospital (its own, newest first), logistics, administrator, auditor (all, by priority and age) | 200 |
| `GET /api/v1/requests/{id}` | hospital (its own), logistics, administrator, auditor | 200 |
| `GET /api/v1/requests/{id}/history?page&size` | hospital (its own), logistics, administrator, auditor | 200 |
| `POST /api/v1/requests/{id}/cancel` (`If-Match`) | hospital (its own) | 200 |
| `POST /api/v1/requests/{id}/dispatch` (`If-Match`) | logistics | 202 |
| `POST /api/v1/requests/{id}/deliver` (`If-Match`) | logistics | 202 |

Errors are RFC 7807 (`application/problem+json`); `type` is `https://yawar.ec/problems/<code>`.

### Routes for the edge (YAW-261)

Not served from outside yet. When this branch meets YAW-261, `edge/routes.yaml` needs:

```yaml
services:
  ms-distribution: { port: 8085 }

routes:
  # ---- ms-distribution ----
  - path: /api/v1/requests
    service: ms-distribution
    methods:
      GET: { roles: [hospital, logistics, administrator, auditor] }   # a hospital gets only its own
      POST: { roles: [hospital, logistics] }   # logistics names the hospital in the body
  - path: /api/v1/requests/{id}
    service: ms-distribution
    methods:
      GET: { roles: [hospital, logistics, administrator, auditor] }
  - path: /api/v1/requests/{id}/history
    service: ms-distribution
    methods:
      GET: { roles: [hospital, logistics, administrator, auditor] }
  - path: /api/v1/requests/{id}/cancel
    service: ms-distribution
    methods:
      POST: { roles: [hospital] }
  - path: /api/v1/requests/{id}/dispatch
    service: ms-distribution
    methods:
      POST: { roles: [logistics] }
  - path: /api/v1/requests/{id}/deliver
    service: ms-distribution
    methods:
      POST: { roles: [logistics] }
```

The headers it needs (`If-Match`, `Idempotency-Key`; `ETag`, `Location`) are already in the `cors` block of that file.

## Concurrency

| Case | Mechanism |
|---|---|
| Two people change one request | `SELECT … FOR UPDATE` and the version of `If-Match`: one wins, the other gets 412 `stale-request` |
| A person and an answer of ms-inventory | the same row lock; whoever comes second sees the new state |
| The same create twice | unique (`hospital_code`, `idempotency_key`) with `ON CONFLICT DO NOTHING` |
| The same event twice | inbox of `yawar-platform` in the transaction of the handler |
| Two replicas run the dispatcher or the timeout | `pg_try_advisory_lock`, and `FOR UPDATE SKIP LOCKED` on the rows |

## Configuration

Environment variables only; nothing secret has a default and nothing secret is in the repository.

| Variable | Default | Purpose |
|---|---|---|
| `DISTRIBUTION_DB_HOST`, `_PORT`, `_NAME`, `_USER`, `_PASSWORD`, `_SSLMODE`, `_POOL_SIZE`, `_URL` | `localhost`, `5432`, `distribution_db`, `distribution_app`, *(none)*, `prefer`, `8`, from the parts | PostgreSQL, as in ms-inventory |
| `DISTRIBUTION_PORT` | `8085` | HTTP port |
| `DISTRIBUTION_DISPATCHER_ENABLED`, `DISTRIBUTION_DISPATCHER_INTERVAL` | `true`, `500ms` | priority dispatcher |
| `DISTRIBUTION_MAX_IN_FLIGHT` | `5` | reservations without an answer, at most |
| `DISTRIBUTION_AGING_STEP` | `15m` | waiting that counts as one priority level |
| `DISTRIBUTION_MAX_ATTEMPTS` | `3` | reservations of one request before it is FAILED, without the expired ones |
| `DISTRIBUTION_MAX_EXPIRIES` | `4` | reservations in a row that nobody dispatched, before it is FAILED |
| `DISTRIBUTION_HOSPITALS` | `quito-hcam,guayaquil-htmc` | hospitals logistics can name, until RF-24 |
| `DISTRIBUTION_SAGA_TIMEOUT`, `DISTRIBUTION_SAGA_SWEEP_CRON` | `5m`, every 30 s | timeout of a step |
| `RABBITMQ_*`, `KEYCLOAK_*`, `CONFIG_SERVER_*`, `EUREKA_*`, `OTEL_EXPORTER_OTLP_ENDPOINT` | local | as in the other services |

Flyway runs at startup with the role of the service: `distribution_request`, `request_unit`, `request_status_history`, plus
`outbox` and `inbox` of `yawar-platform`. The table `saga` of YAW-DOC-07 is not separate: its state is the step, the
attempts and the reservation of `distribution_request`.

## Run and build

```bash
# local stack: platform + both halves of the saga (set DISTRIBUTION_DB_PASSWORD in deploy/local/.env first)
make up PROFILE=platform && make up PROFILE=inventory && make up PROFILE=distribution

./mvnw -pl ms-distribution -am verify     # unit and integration tests, JaCoCo gate
./mvnw -pl saga-e2e-tests -am verify      # the above, ms-inventory, and the saga with both real services
```

Tests: domain (`DistributionRequestTest`, `SagaCompensationTest`, `DispatchPolicyTest`), integration with PostgreSQL and
RabbitMQ (`*IT`), security by role and between hospitals (`DistributionSecurityIT`), the OpenAPI contract
(`DistributionOpenApiContractIT`), the events against the AsyncAPI file (`RequestEventsContractIT`), the saga end to end ([`saga-e2e-tests`](../saga-e2e-tests)) and k6
(`make load-distribution`, written and not run yet).

In Kubernetes it is switched off (`ms-distribution.enabled: false`): see
[deploy/helm/yawar](../deploy/helm/yawar/README.md).
