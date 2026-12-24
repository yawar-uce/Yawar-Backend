# ADR-054: ms-traceability: append-only ledger with a hash chain, the chains of the units, who sees the donor

- Status: Proposed (local draft)
- Date: 2026-12-23
- Related: YAW-379, YAW-380, YAW-381, YAW-382, YAW-383, YAW-261; C-02, C-05, C-09; ADR-047, ADR-050; YAW-DOC-07 §7.3.9, §7.5

## Context
An auditor must be able to follow a blood unit from the donation to the hospital and trust that nobody changed the record.
Every service already publishes its facts to `yawar.events`. They can arrive late, twice or in another order, and the
service that keeps the record has its own database (RD-01) and asks nobody (C-02).

## Decision

### 1. One table that only grows, chained by hash
`event_ledger` keeps every domain event once (`UNIQUE (event_id)`). Triggers refuse UPDATE, DELETE and TRUNCATE. Each row
stores the SHA-256 of its content together with the hash of the row before it; the exact text that is hashed is in
`docs/asyncapi/ms-traceability.yaml`, so anybody can recompute it. `ledger_head` holds the last position and hash. It is
locked while a row is added, so the positions have no gaps, and it also shows when the end of the ledger was cut off.

This makes a change visible; it does not make it impossible. The service owns its tables, so its role could drop the
triggers. Somebody who rewrites every row after the changed one **and** the head leaves a valid chain. Publishing the
head outside the database would close that gap and is not part of this version.

### 2. The payload is stored without `userId`
The events carry ids, never personal data. `userId` is the only id that leads to an account, and the ledger can never
delete it, so it is removed before the row is hashed and stored. `donorId` stays: without it a donation cannot be followed,
and after a deletion it no longer leads to a person (ADR-047).

### 3. The chain of a unit is a projection of the ledger
`unit_trace` is rebuilt from the events that name the unit each time one arrives. The order of arrival does not matter,
and a missing link (`DONATION`, `RESERVATION`…) is reported instead of guessed. Changing the rules raises
`RebuildChains.VERSION` and the service projects everything again when it starts, under an advisory lock.

### 4. Who sees what
| Role | Units | Donor of a unit | Ledger, export, integrity |
|---|---|---|---|
| logistics | yes | no: the field is absent and the filter answers 403 | no |
| auditor, administrator | yes | the `donorId` | yes |

An auditor can relate a `donorId` with the blood type of its unit. That is health data under the LOPDP even without a
name, which is why the role is needed and the file is sent with `no-store`. At rest it is protected by the encryption of
the volume (ADR-050).

### 5. No partitions and no replay in the first version
- A partitioned table needs the partition key in every unique index, and `event_id` alone must stay unique. With the
  expected volume one table with indexes is enough.
- The ledger starts with the first event after the deployment. Earlier ones are not asked for again: the other services
  delete their published outbox rows. Units from before show their missing links.

## Alternatives
- **Kafka topic `yawar.events.history` as the record** (YAW-DOC-07): it keeps 30 days and needs Debezium, which is not
  deployed. The service binds a queue to `yawar.events`, which already carries every event.
- **Only revoke UPDATE and DELETE from the role**: the role owns the tables because it runs the migrations, and an owner can
  grant them back. The triggers also stop a mistake made by hand.
- **Update the chain of a unit event by event**: each order of arrival would need its own rule.

## Consequences
- (+) `GET /integrity` names the first broken position, in batches of 5 000 rows.
- (−) Every write waits for the lock of the head: one row at a time in the whole service.
- (−) `schemaVersion` and `causationId` of the envelope are not stored.
- (−) The inbox remembers 30 days; after that only `UNIQUE (event_id)` stops a repeated event, which is enough here.
- (−) The detail of a unit reads every excursion of its fridges. With years of data it will need a limit.
- (−) The ledger has no retention period. It has to be decided together with the legal basis (LOPDP).

## Documents to update
The Word files are not changed by this ADR.

| Document | Section | Change |
|---|---|---|
| YAW-DOC-07 | §7.3.9 (ms-traceability) | RabbitMQ queue instead of the Kafka history; tables `event_ledger`, `ledger_head`, `unit_trace`, `unit_link`, `event_ref` |
