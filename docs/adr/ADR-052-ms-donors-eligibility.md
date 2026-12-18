# ADR-052: ms-donors eligibility by time (RN-01), published as versioned snapshots; the donation consumer; consent granted

- Status: Proposed (local draft)
- Date: 2026-12-11
- Related: YAW-43; HU-03, HU-05; RF-11, RN-01; C-02, C-05; ADR-006, ADR-046, ADR-047, ADR-048; YAW-DOC-07 §8.4, §8.5

## Context
ms-appointments decides whether a donor may book from a local projection of `donors.eligibility.changed` (ADR-048) and
records every donation at intake (`appointments.donation.recorded`, called `DonationRegistered` in the Jira text; the
YAW-DOC name wins). ms-donors owns the rule, which RN-01 states as a minimum interval between two donations. RF-11 says
the rule is time-based and has no clinical criteria. Three facts shape the design:

- Events are delivered at least once and **with no ordering guarantee** (ADR-048): replicas, retries and the retry queue
  reorder them, and a consumer may see the same one twice.
- A token carries the Keycloak subject (`sub`), not the donor id, and C-02 forbids ms-appointments from asking.
- Donors already exist when this ships, and ms-appointments has no row for them.

## Decision

### 1. The rule: months, by sex, configurable
`MinimumIntervalPolicy` (domain, plain Java) reads `yawar.donors.eligibility.min-interval.male` (default `P3M`) and
`.female` (default `P4M`), both `java.time.Period` in **months** because RN-01 speaks of months. The next date is
`lastDonationDate.plus(period)`, so a month end clamps (30 November plus three months is 28 February). A donor whose sex
is not known gets the later of the two dates, so the rule is never shorter than the donor's own. Only whole months are
accepted (`P1Y` is read as 12 months); a period with days, or one that is zero or negative, stops the service at startup
with a message that names the property. There are no clinical criteria. "Today" is the local date in
`America/Guayaquil`, as in ms-appointments; the donation date is the `date` of `DonationRecorded`, already local.

`DonorEligibility` (value object) is `(eligible, nextEligibleDate)`: eligible has no date; a deferral has the first date
the donor may donate; an anonymized donor is not eligible and has no date.

### 2. Stored state, one source for the event
The donor row holds `eligible`, `next_eligible_date` and `eligibility_published_at` (migration V9; a partial index serves
the release job, another the backfill). The stored dates are computed when something changes (a donation, a new sex),
so changing the configured interval applies to the next change, not retroactively. `last_donation(donor_id,
donation_date, donation_id)` is the projection of the latest donation; `aggregate_version` was dropped from it, because
the latest date (`GREATEST`) commutes and needs no version. The table was empty.

### 3. `donors.eligibility.changed`: a snapshot of the stored columns
Payload exactly `donorId`, `userId`, `eligible`, `nextEligibleDate`, `profileComplete`, always written, null included.
Envelope: aggregate type `donor`, aggregate id the donor id, **`aggregateVersion` the donor version**. `nextEligibleDate`
is set only when `eligible` is false and the date is after today; a date that has passed is never published (ADR-048: a
passed date does not lift a deferral, a new snapshot does).

Two rules make the stream order-independent:
1. **The snapshot is read from the stored columns** in the transaction that changed them, after the last change, and
   appended to the outbox in that same transaction (rollback leaves no row). Publishing never changes the version.
2. **Every change to the snapshot moves the donor version in that same transaction**, so no version carries two different
   snapshots. The one exception is the first publication of a donor that never had one (backfill), which takes the
   current version, and happens once because it sets `eligibility_published_at`.

Publication points: registration (`GET /donors/me` that creates the donor; version 0); `PUT /donors/me` when
`profileComplete` changes in either direction, or when a new sex changes the stored eligibility of a donor that has a
donation (a new sex that changes nothing publishes nothing); the anonymization (`DELETE /donors/me`: no `userId`, not
eligible, profile incomplete, and the final version, which is above that of the consent revocations of ADR-047); the
consumer of `DonationRecorded` when its recomputation changes `(eligible, nextEligibleDate)`; and the job below.

### 4. EligibilityPublicationJob
Hourly (local time), one replica (session advisory lock, as the NO_SHOW job of ms-appointments), batches of 200 in their
own transactions with `FOR UPDATE SKIP LOCKED`:
- **Release**: `eligible = false AND next_eligible_date <= today` becomes eligible, version + 1, snapshot published.
  Nothing else lifts a deferral.
- **Backfill**: donors that are not anonymized and have `eligibility_published_at IS NULL` get their snapshot at the
  current version, no bump. This is how the donors that existed before reach ms-appointments, and how a donor inserted
  by a migration or a script does.

A deferral that ends is therefore visible to ms-appointments up to one hour late; meanwhile the donor can already book
slots on or after the date.

### 5. No ordering guarantee, and why it does not matter
A consumer keeps, per donor, the snapshot with the highest `aggregateVersion` and ignores the rest (ms-appointments does).
Because of rules 1 and 2 above, whatever arrives late, early or twice is either the same snapshot or an older one, so
the projection converges to the stored state. The `eventId` deduplication of the inbox is an optimization, not a
requirement. In ms-donors the same holds on the consuming side: two donations commute (`GREATEST`), so their order is
irrelevant.

### 6. `userId`: the single documented exception
`userId` is the opaque Keycloak subject. It is the only link from a caller's token to a donor that works without a
REST call (C-02). It is an exception to "no Keycloak user id in events" (ADR-046 keeps consents out of events, ADR-047
keeps the outbox free of personal values), accepted here and in ADR-048, **pending confirmation by the product owner; it is not to be promoted to qa before
that confirmation**.
Limits: no name, no e-mail, nothing else about the person; ms-traceability and ms-analytics must drop the field when they
store the event; it is null once the donor is anonymized, and at that moment ms-donors **overwrites it with null in the
outbox rows of that donor**, so the table keeps no `sub` of a deleted account (ADR-047 said the outbox holds no personal
values; this keeps it true). What the broker, the Kafka history (30 days) and consumers already hold is theirs to drop.

Edge case of the scrub: a row that the relay already sent but has not yet marked as published can be sent again, now with
`userId` null, at the same version. It is harmless: the anonymization snapshot has a higher version, so the consumer
keeps that one. A future CDC connector (Debezium on the outbox, YAW-DOC-07 §8.5) must ignore the UPDATEs of the outbox
table, or the scrub would appear as a second event.

### 7. `donors.consent.granted`
A real grant of a consent (`POST /donors/me/consents`) publishes `donors.consent.granted` `{donorId, purpose,
policyVersion, grantedAt}` through the outbox with the bumped donor version. Registration does not (the first consent
travels in `DonorRegistered`) and neither does a repeated grant. Until now a grant published nothing; ms-appointments does
not use it, ms-campaigns and ms-notifications need it to know a donor opted in to `COMMUNICATIONS`.

### 8. The consumer of `DonationRecorded`
Queue `donors.donations` (quorum, retry queue with 30 s TTL, dead-letter queue after 5 attempts, as the platform defines)
bound to `appointments.donation.recorded`; `BaseConsumer` with the idempotent inbox. A message that does not fit the
contract of ms-appointments is not retried: it goes to the dead-letter queue at once. In the inbox transaction it locks
the donor row, raises `last_donation` with `GREATEST(donation_date)`, recomputes, and only if `(eligible,
nextEligibleDate)` changed, updates the donor, increments the version and appends the snapshot. A recomputation that
changes nothing publishes nothing. An unknown donor is a contract violation (non-retryable). The donation of an anonymized
donor is accepted (ADR-047): `last_donation` is updated and nothing is published.

### 9. Deployment order and the loss window
The outbox relay treats an event that no queue is bound to as published (the exchange routes it nowhere and the publisher
confirm succeeds). The queue `appointments.eligibility` is declared by ms-appointments. Therefore **ms-appointments must
be deployed before ms-donors with YAW-43**; if ms-donors goes first, the backfill and the registrations of that window
are marked as published and lost, and those donors cannot book (no row in the projection, ADR-048). Recovery is to
publish again:

```sql
UPDATE donor SET eligibility_published_at = NULL, version = version + 1 WHERE anonymized_at IS NULL;
```

The version must be bumped too: resetting only the flag could publish a different payload at the same version, which a
consumer ignores. The job then publishes every snapshot again (backfill, at the new version). The same procedure covers
a lost broker or a purged queue.

### 10. Data classification
The date of the last donation, the next eligible date and the `eligible` flag are health-related data (requirements
§7.1, RNF-02). They are protected by encryption of the storage at rest (the database volume, RDS with
`storage_encrypted`, ADR-050) and by role-based access in the endpoints. They are not encrypted by field: `GREATEST` and
the partial index of the release job need plaintext, unlike the blood type (ADR-046). The `last_donation` of an
anonymized donor is kept on purpose (ADR-047).

### 11. RN-01 is configured in two services
The interval lives in ms-donors (`yawar.donors.eligibility.min-interval.male` and `.female`) and, as a safety net at
intake, in ms-appointments (`yawar.appointments.intake.min-interval`). They are changed together, and the intake value
must never be longer than the shortest interval of ms-donors, or the safety net would reject a donation that ms-donors
allows. The deployment values (compose and the Helm chart) document the coupling next to both settings.

## Consequences
- (+) Booking works while ms-donors is down, and an event delivered twice or out of order cannot corrupt the projection.
- (+) The rule is configurable without code and testable without time (`today` is a parameter).
- (-) **ETag.** Any version bump changes the `ETag` of `GET /donors/me`: the release job, the consumer and the consent
  changes all move the version. A donor who loaded the profile, and then had a deferral end or a donation recorded,
  gets `412` on the next `PUT /donors/me` with the old `ETag`, though nothing visible in the profile changed; one `GET`
  gives the new `ETag` and the second `PUT` succeeds. The response of `GET /donors/me` does not carry the eligibility
  today, so the client cannot tell why. Separating the version of the profile from the version of the snapshot would
  avoid it, at the cost of a second version in the event; not done.
- (-) The release is hourly, not at midnight: a deferral that ends is published up to one hour late.
- (-) The outbox is scanned by `aggregate_id` when an account is deleted (no index; the table is purged after 7 days).
- (-) ADR-047 said the revocation of `DATA_PROCESSING` carries the highest version of a deletion, and that the outbox
  holds no personal values; ADR-047 carries an "amended by ADR-052" note for both. The anonymization snapshot now has
  the highest version and the revocation is second. `donors.consent.revoked` consumers are not affected, they compare
  only revocations.
- (-) The LOPDP export (ADR-047) gains the last donation date and the next eligible date, because `last_donation` is fed.
- (-) The stored eligibility of a donor is not recomputed when the configured interval changes.
- Untested here: the interaction with the real ms-appointments consumer (checked against its contract only).

## Alternatives considered
- **A `donor_id` claim in the Keycloak token** (a mapper that writes the donor id into the access token). It removes the
  need for `userId` in events: ms-appointments would read `donorId` from the token. Rejected: ms-donors creates the donor
  lazily after the Keycloak account (ADR-046), so the id does not exist when the first token is issued and cannot be a
  claim without ms-donors writing back to Keycloak (a new dependency, a user attribute to keep in step with an
  anonymization, and tokens already issued that lack it). It would also make Keycloak part of the booking path.
- **Ordering with a sequence number or a single active consumer**: it limits throughput and still fails on redelivery;
  versioned snapshots need neither.
- **Publishing deltas** ("donation recorded, deferred until") instead of snapshots: the consumer would need the order and
  the full history to be right.
- **Publishing a date that has passed and letting the consumer decide**: contradicts ADR-048, whose consumer treats it as
  not eligible without a date.
- **Midnight cron only**: one more trigger for the same work; the hourly job is idempotent and covers the day change.

## References
YAW-DOC-07 §8.4, §8.5, §9.2; RN-01, RF-11, HU-03; ADR-046, ADR-047, ADR-048; docs/asyncapi/ms-donors.yaml and
docs/asyncapi/ms-appointments.yaml.
