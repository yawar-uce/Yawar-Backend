# ADR-048: ms-appointments booking model: capacity by conditional UPDATE, eligibility projection fed by events and donation recording at intake

- Status: Proposed (local draft)
- Date: 2026-12-10
- Related: YAW-237, YAW-238, YAW-239, YAW-240, YAW-43; HU-03, RF-15, RN-01, RN-02, RN-04; C-02, C-05, C-08; ADR-006, ADR-007, ADR-036, ADR-045; YAW-DOC-07 §7.3, §8.4, §8.5, §9.5

## Context
ms-appointments owns donation points, slots, appointments and the record of each donation. Several donors compete for
the last place of a slot, a donor may hold only one active appointment (RN-02) and a closed point must release its
future appointments (RN-04). The booking rules depend on the donor's eligibility, which belongs to ms-donors, and C-02
forbids REST between services. The Jira tasks name the path `/donation-points` and the event `DonationRegistered`; the
YAW-DOC name them `/points` and `DonationRecorded` (messaging §8.4/8.5, RF-15).

## Decision
**Schema** (`appointments_db`, PostgreSQL, outbox/inbox from `yawar-platform`):

| Table | Columns and constraints |
|---|---|
| `donation_point` | id, type FIXED/TEMPORARY, name, address, lat, lon, valid_from, valid_to, status ACTIVE/CLOSED, version |
| `point_schedule` | point_id, day_of_week, opens, closes, slot_minutes, capacity |
| `slot` | id, point_id, starts_at, capacity, booked, retired, version; CHECK 0 <= booked <= capacity; UNIQUE(point_id, starts_at) |
| `appointment` | id, donor_id, slot_id (nullable, ON DELETE SET NULL), point_id, starts_at, date (America/Guayaquil), status BOOKED/CANCELLED/COMPLETED/NO_SHOW, cancel_reason, idempotency_key, version; partial UNIQUE(donor_id, date) WHERE status <> 'CANCELLED'; partial UNIQUE(donor_id) WHERE status = 'BOOKED' (RN-02); UNIQUE(donor_id, idempotency_key) |
| `donation` | id, appointment_id UNIQUE, donor_id, point_id, donated_at, date (America/Guayaquil date of donated_at), recorded_by, idempotency_key UNIQUE with CHECK length 8 to 64, created_at |
| `eligibility` | donor_id PK, user_id UNIQUE (nullable), eligible, next_date, profile_complete, aggregate_version; written only by events |

**Booking.** One transaction runs
`UPDATE slot SET booked = booked + 1, version = version + 1 WHERE id = :slot AND booked < capacity AND starts_at > now() AND point ACTIVE`.
Zero rows gives 409 `slot-full` (422 `point-closed` when the point is closed). Then the appointment is inserted; a unique
violation rolls back the whole transaction and answers 409 `already-booked`. The database arbitrates; there is no
application lock on slots and no Redis idempotency (the DB unique key is the fallback, §9.5). The only extra lock is the
advisory lock of the Idempotency-Key, taken first (see "Idempotency-Key").

**Cancel**: `UPDATE appointment ... WHERE status = 'BOOKED'` and `booked - 1` in the same transaction. **Reschedule** is
one transaction, locking both slots in id order.

**Closing a point** (HU-10 scenario 2, RN-04) runs in one transaction, retried with `RetryingTransaction` like
booking. It updates the point row (status CLOSED, version + 1), then cancels every BOOKED appointment of the point
whose slot has not started, with reason `POINT_CLOSED`: each one counts its place back and publishes its own
`appointments.appointment.cancelled` event in the outbox. A booking that races the close either committed first (the
booking holds the point `FOR SHARE`, so the close waits and then cancels it) or starts after it and answers 422
`point-closed`; no BOOKED appointment is left on a closed point. Appointments whose slot has already started are left to
the NO_SHOW job. Closing again changes nothing and publishes nothing. Afterwards the free future slots are deleted,
except those that an appointment references (any status): such a slot is kept, so the cancelled appointment keeps its
`slotId`, a replay of the original booking still finds it, and the `slotId` of its `cancelled` event names an existing
row. Kept slots belong to a CLOSED point, which is never offered and takes no booking, so they are harmless. A
reschedule racing the close answers 412 `stale-appointment` when the close won (the appointment changed version), and
the retry with the fresh ETag then answers 409 `appointment-not-bookable-state`.

**Cancel and reschedule in detail.** Both first lock the appointment with
`WHERE id = :id AND donor_id = :donor FOR UPDATE`, so another donor's appointment is indistinguishable from a missing
one (404 for both) and its row is never locked by a stranger (T01). A caller without an eligibility row gets 409
`donor-not-ready` when booking and 404 when cancelling or rescheduling. A reschedule updates the same appointment row
(new slot, point and start time, version + 1): RESCHEDULED is never stored as a status. For events the service
publishes `appointments.appointment.cancelled` with reason RESCHEDULED for the freed slot and
`appointments.appointment.booked` for the same `appointmentId`. Events are delivered at least once and with no
ordering guarantee, so the pair is correlated by `appointmentId` and `slotId`, never by position. Both events of a
reschedule carry the same `aggregateVersion`. The rule for consumers: a `cancelled` with reason RESCHEDULED never
changes the state of the appointment (it only frees the slot it names); for an equal `aggregateVersion`, `booked`
wins. Eligibility is checked again for the new date. A slot that has already started can be neither cancelled
nor rescheduled (422 `slot-in-the-past`), so cancelling is no way to dodge NO_SHOW; YAW-240 marks the past BOOKED
appointments as NO_SHOW. "Started" is decided by the database clock only, with one `now()` read per transaction, the
same clock the conditional UPDATE uses when booking. The database clock also decides "today" for recording at intake,
for the intake list and for the NO_SHOW job (always as a local date in America/Guayaquil); the service clock is kept
only for the local dates of eligibility and point validity. Cancel follows the lock order below: it locks the appointment, then the point `FOR SHARE`, then the slot
(`lockInOrder`) before it releases the place, so it cannot interleave with a point edit. A slot that any appointment
references, whatever its status, is never deleted by an edit or a close (`NOT EXISTS` in the delete), so a cancelled
appointment keeps its `slotId`. `appointment.slot_id` stays nullable with ON DELETE SET NULL and `point_id` and
`starts_at` live on the appointment, as a schema safety net only: no application path deletes a referenced slot. A
BOOKED appointment always has a slot (CHECK).

**Order of checks when booking.** Known caller, replay of the Idempotency-Key, slot exists, eligibility, then the
conditional UPDATE of the slot (`slot-full`, `point-closed`, `slot-in-the-past`), then the insert, where the unique
indexes answer `already-booked` (RN-02). So a full slot is reported before an existing appointment. One appointment
per local day counts every status except CANCELLED, so it also blocks booking again the same day after a NO_SHOW:
stricter than RN-02, and intended. Booking does not consult the local `donation` table: the minimum interval since the
last donation is checked only when the donation is recorded (see "Recording at intake"), so a donor may book a date
that recording later refuses.

**Lock order, retries and timeouts.** Appointment row, then the point row `FOR SHARE`, then the slot rows in id order.
Closing a point (RN-04) takes the point row first and then its appointments, the opposite order, so it runs with the
same bounded retry (`RetryingTransaction`) on SQLSTATE 40P01 (and 40001) as booking, cancel and reschedule: 3 attempts,
each in a fresh transaction. A lock that is not obtained within `lock_timeout` (2 s) ends
the operation with 503 `busy-try-again` and `Retry-After`; nothing has changed and the request can be repeated. The
same 503 answers when the 3 attempts all end in a deadlock or serialization failure, not a 409 `concurrent-change`
(the appointments operations never answer that one). Each attempt is `REQUIRES_NEW`, so `BookingService` must not be
called inside another transaction: the caller would hold two pool connections at once. For that reason closing a
point does not call `BookingService`; it cancels the appointments itself, with the lock order and retry above.

**Idempotency-Key.** 8 to 64 characters of `[A-Za-z0-9._:-]` (a UUID fits), else 400 `idempotency-key-invalid`; missing
or blank gives 400 `idempotency-key-required`. The booking transaction starts with
`pg_advisory_xact_lock(hashtextextended(donor_id || ':' || key, 0))`, before the lookup and before any place is taken,
so a parallel repeat waits for the first request and then finds the stored appointment, even when the first one took
the last place (waiting on the slot row instead would end in a false 409 `slot-full`). Then the lookup by
(donor, key), and `UNIQUE(donor_id, idempotency_key)` with `INSERT ... ON CONFLICT DO NOTHING` as the arbiter: zero rows
means the key was used before (a second line of defence if two attempts still race; the loser rolls back, giving its
place back, and returns the stored appointment). The same key and the same slot return the stored appointment; the same
key for another slot answers 422 `idempotency-key-reused`. A replay of the POST answers 201 again with the stored
appointment, also when it was cancelled later, for instance by the close of its point (the slot is kept, so the
stored appointment still names it). There is no "409 while in progress", which replaces that
wording of YAW-DOC-07 §9.5. After the appointment was rescheduled, a repeat of the original request names another slot
and is refused with 422 as well.

**Eligibility contract (YAW-43).** With `today` the current local date: `eligible = true` accepts any date.
`eligible = false` with `nextEligibleDate` after today accepts only slots whose local date is on or after it, and
otherwise answers 422 `not-eligible` carrying that date (HU-03 scenario 3). `eligible = false` with no date, or a date
that is today or in the past, always answers `not-eligible` without a date: a date that passes does not lift a
deferral, so ms-donors lifts it with a new event `eligible = true`. `profileComplete` is enforced only at intake
(YAW-240), not when booking. A Keycloak subject that moves to another donor is cleared from the old row in the same
transaction (`user_id` is nullable and unique), so that event does not end in the dead-letter queue.

**Editing a point** (schedule, validity window or capacity) regenerates its slots in the same transaction: future slots
with no bookings and no appointment at all that are no longer produced by the new schedule are deleted, and the rest go through an upsert: a new
slot is inserted and a future one the schedule still produces takes the new capacity, also when it has bookings, but
never below them (`ON CONFLICT (point_id, starts_at) DO UPDATE SET capacity = GREATEST(new capacity, booked) WHERE
starts_at > now()`). Existing appointments are always honoured by an edit. No operation lets staff cancel a single appointment: only closing the point (`status` CLOSED) cancels its future BOOKED appointments, with `cancelReason` `POINT_CLOSED`. A slot that any appointment
references is never deleted (also when it is free again after a cancellation). A kept slot
that the new schedule or validity window no longer produces is marked `retired` in the same transaction (and unmarked
if a later edit produces it again): it is not listed and takes no new place, neither by booking nor by a reschedule
into it (both answer `slot-full`), while its appointments stay valid and can be cancelled or moved out. The periodic
generation job only inserts (`ON CONFLICT DO NOTHING`) and reads each point with `FOR SHARE` in its own transaction,
so it waits for an edit in progress, or makes the edit wait for it, and never inserts slots of an old schedule. A
FIXED point carries no validity dates (they are rejected), a slot lasts at least 5 minutes, and a TEMPORARY point
whose `valid_to` is before today is rejected (422) on creation and on edit; closing such a point stays possible. The
slots kept by a close are marked retired too: they belong to a CLOSED point, so they are not listed and take no place,
which makes them harmless; nothing ever cleans them.

**Visibility of a TEMPORARY point.** It is listed and bookable from its creation until the end of its validity window
(`today <= valid_to`, status ACTIVE), so donors can book a drive in advance; its slots exist only inside the window.
This reads "temporary points only while active" (YAW-238 Sc1) as "not expired and not closed"; the product owner
confirmed it on 10 December 2026.

**Eligibility projection.** ms-appointments consumes `donors.eligibility.changed` on queue `appointments.eligibility`
(BaseConsumer, inbox; an event with an older or equal `aggregate_version` is ignored). The payload gets additive fields
`donorId`, `userId` (the Keycloak `sub`), `eligible`, `nextEligibleDate`, `profileComplete`, defined in YAW-43. ms-donors
publishes it on registration, profile completion, after `DonationRecorded` and on anonymization. No row yet gives 409
`donor-not-ready` with `Retry-After: 5`; not eligible gives 422 with `nextEligibleDate`. ms-appointments never calls
ms-donors.

**LOPDP exception: `userId` in `donors.eligibility.changed`.** The event carries the opaque Keycloak subject (no name,
no e-mail), the single documented exception to "no Keycloak user id in events". It is needed to map the caller of
`POST /appointments` to a `donorId` with no REST call (C-02), because a token carries the subject, not the donor id.
It is null after anonymization. ms-traceability and ms-analytics must drop the field when they store the event. This
exception awaits the confirmation of the product owner; the AsyncAPI contract says the same.

**REST surface** (`/api/v1`, JWT): documented operations `GET /points`, `POST /points`, `GET /points/{id}/slots`,
`POST /appointments` (Idempotency-Key), `DELETE /appointments/{id}`, `POST /appointments/{id}/donation` (role
recruitment, Idempotency-Key). Added: `GET /points/{id}` (returns an ETag; callers other than recruitment and
administrator get 404 for a closed or expired point), `PUT /points/{id}` (If-Match), `PUT /appointments/{id}`
(reschedule, If-Match), `GET /appointments/{id}` (one of the caller's own, with an ETag), `GET /appointments/me`,
`GET /appointments?pointId&date`. `GET /appointments/me` answers an empty 200 page for a caller without an eligibility
row (a new donor has no appointments yet; it is not an error). A missing If-Match gives 428, a stale one 412, a foreign
resource 403 (an appointment of another donor is 404, as if it did not exist). On both APIs only the strong single
form `"<n>"` matches If-Match: `*`, weak validators and lists give 412. `POST /points`
carries no Idempotency-Key: it is staff-only and not a critical POST, so a client retry may create a duplicate point
(confirmed by the product owner on 10 December 2026).

**Error texts.** Problem details (RFC 7807) carry a stable English code in `type` (and `reason`), and a `title` and
`detail` in Spanish: they are user-facing text shown as they are by the Spanish UI, as in ms-donors. They are fixed
strings that never echo ids, dates or other request data.

**Deliberate deviations.** (1) The API Gateway route and the contract keep `/api/v1/donation-points`, as the Jira task
and the skeleton define it; the documented path is `/points`. (2) The event is named `DonationRecorded`, following
the YAW-DOC, not the `DonationRegistered` of the Jira text.

**Events** (outbox, identifiers only): `appointments.appointment.booked`, `appointments.appointment.cancelled`
(reason DONOR, POINT_CLOSED or RESCHEDULED) and `appointments.donation.recorded` {donationId, appointmentId, donorId,
pointId, donatedAt, date}, with no clinical data. Delivery is at least once with no ordering guarantee (see the
reschedule pair above). The consumers of booked and cancelled are ms-notifications and ms-analytics (YAW-DOC-07 §8.5).

**Recording at intake** (YAW-240, `POST /appointments/{id}/donation`, role recruitment only, Idempotency-Key) is one
transaction, `REQUIRES_NEW` with the same bounded retry. The order, which the tests pin down: advisory lock on the key;
lookup of the key (the same appointment returns the stored donation and writes nothing, another appointment answers
422 `idempotency-key-reused`); `SELECT appointment FOR UPDATE` (404); the state (COMPLETED answers 409
`donation-already-recorded`; CANCELLED or NO_SHOW answer 409 `appointment-not-bookable-state`); the appointment is
dated today, by the local date of the database clock, else 422 `appointment-not-today`; the donor has an eligibility
row (else 409 `donor-not-ready`); the profile is complete, else 422 `profile-incomplete` (HU-03 scenario 3); the
eligibility specification holds for today, else 422 `not-eligible`, the same problem as booking; and a local safety
net in case the projection is stale: no donation of that donor recorded here within
`yawar.appointments.intake.min-interval` (default `P3M`), else 422 `not-eligible` with the date. Then the conditional UPDATE to COMPLETED, the `donation` row and
the outbox row. Intake takes no point or slot lock and does not touch `slot.booked`: the place stays taken.

**NO_SHOW job** (YAW-240). Every hour and at 00:05 local time, one replica (session advisory lock) marks as NO_SHOW the
BOOKED appointments whose local date (America/Guayaquil) is before today by the database clock, in batches of 500, each
in its own transaction with `FOR UPDATE SKIP LOCKED`, so a row held by intake, a donor or a close is taken by the next
run. It publishes nothing and does not change `slot.booked`. After it ran the donor may book again (RN-02).

**Intake list** (YAW-240, `GET /appointments?pointId&date`, role recruitment): the non-cancelled appointments (BOOKED,
COMPLETED, NO_SHOW) of one point and local date by start time, with ids, status, `profileComplete`, `eligibleToday` and
the donation id, and no names or contact data. `startsAt` comes from `appointment.starts_at`, not from the slot. The
four statuses of an appointment are BOOKED, CANCELLED, COMPLETED and NO_SHOW. The list emits no
`PersonalDataAccessed` (RF-51): it returns only pseudonymous identifiers (donor, appointment and donation ids) and
two booleans, never a name, contact data or blood type, and it is bounded to the current local date plus or minus one
day, so it exposes no more than the recruitment role already needs at the desk. The date is read from the database
clock; another date answers 400.

**ms-donors side (YAW-43).** Queue `donors.donations` is bound to `appointments.donation.recorded`. In the inbox
transaction ms-donors upserts `last_donation` with `GREATEST(donation_date)`, recomputes eligibility (RN-01, minimum
interval configurable) and publishes `EligibilityChanged`.

**Fallbacks.** RabbitMQ down: the outbox buffers. ms-donors down: the projection is stale and the rule is re-checked at
recording. Database down: readiness fails and the API Gateway circuit breaker answers 503.

**Readiness without the broker** (YAW-341, every microservice). `/health/ready` includes the database and not RabbitMQ:
with the broker down every pod would leave the Service at once, for a fault that only delays the events. The API answers,
a write commits with its event in the outbox, and the relay publishes it about a minute after the broker is back at the latest; a
pod that starts meanwhile is ready too. The outage stays visible to alert on it: the gauge `rabbitmq.connections`
(`rabbitmq_connections` in Prometheus) is 0, and the health contributor `rabbit` is DOWN. YAW-DOC-07 §9.4 ("Health
Check") and §12.3 ("Probes") still say "DB and broker" and must be corrected.

## Consequences
- (+) No oversell and no double booking under concurrency, with no distributed lock; one transaction per operation.
- (+) Booking works while ms-donors is down, using the last projection.
- (-) The service exposes 11 operations; five of the six documented ones exist as written and `GET /points/{id}/slots`
  has no operation of its own (the slots are embedded in `GET /points` and `GET /points/{id}`). Six operations are added,
  so the documented surface of 27 becomes 32; the OpenAPI and YAW-DOC-07 §6.1 must be updated.
- (-) `EligibilityChanged` gains additive fields, among them `userId` (see the LOPDP exception); consumers must ignore
  unknown fields.
- (-) Slots referenced by appointments of a closed or edited point are never cleaned up.
- (-) The donation history sits in ms-appointments under the pseudonymous `donorId`. It is health-related data and is
  protected by encryption at rest of the storage (the database volume, RDS storage encryption in the cloud) plus
  role-based access (recruitment only); there is no column-level encryption, because the table holds no clinical value.
- (-) A new donor sees `donor-not-ready` until the first event arrives.
- Open gaps (follow-up): staff edit of donor data at intake (HU-03 scenario 3, RF-15) has no ms-donors endpoint beyond
  `PUT /donors/{id}/blood-type`; appointments and donations are not part of the data export (ADR-047), and BOOKED
  appointments of a deleted donor are not cancelled.
- Open gap (needs its own Jira task): staff are not scoped to a site or point. Any `recruitment` user can record a
  donation for any appointment of today and read the intake list of any point. The tokens already carry a `site`
  claim that a later task can check against the appointment's point.
- Open gap: there is no void or correction flow for a donation recorded by mistake (the row and the event are final).
  A late recording after local midnight is refused (`appointment-not-today`) and the appointment becomes NO_SHOW.
- Open gap: migration V4 is immutable and lacks constraints that a follow-up migration should add: `date` equal to the
  local date of `donated_at` (CHECK), the donor of the donation equal to the donor of its appointment, and no UPDATE or
  DELETE on `donation` (trigger or revoked privileges).

## Alternatives considered
- REST call to ms-donors for eligibility: breaks C-02 and couples availability.
- Optimistic locking (`version`) on the slot: hot slots would produce retry storms; the conditional UPDATE is one
  statement. `version` stays for If-Match on the API.
- Plain UNIQUE(donor_id, date): would block re-booking after a cancellation; the partial index excludes CANCELLED.
- Redis for idempotency keys: another failure mode; the DB unique constraint is already the documented fallback.
- A second projection fed by `ProfileCompleted`: two sources to order; one event with `aggregate_version` is enough.

## References
YAW-DOC-07 §7.3, §8.4, §8.5, §9.5; YAW-DOC-03 HU-03; RF-15; RN-01, RN-02, RN-04; Jira YAW-237..240, YAW-43.
