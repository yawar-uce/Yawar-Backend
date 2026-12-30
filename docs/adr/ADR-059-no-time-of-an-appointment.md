# ADR-059: ms-campaigns keeps no time of an appointment and no travelling id of an invitation

- Status: Proposed (local draft; the service is off in every environment)
- Date: 2026-12-27
- Related: YAW-430; ADR-057 §3 (amended: "with the whole ledger nobody joins the two" was not true); ADR-054 (the
  ledger), ADR-055 (ms-notifications); LOPDP art. 10 (minimization) and 26 (health data)

## Context
ADR-057 keeps no donor id in `campaigns_db`, so that nobody learns which donor a campaign for a blood type reached. The
integration test of privacy joined them anyway, by the clock:

- `campaigns_db.appointments.bookedAt` was the `occurredAt` of `appointments.appointment.booked`, to the millisecond.
  The ledger of ms-traceability keeps that event with its `donorId`. Equal instants give the donor; the document gives
  the invitation and the campaign; the campaign gives the blood type.
- On the test stack the join named one donor for 21 of 21 appointments that counted for a campaign, by millisecond and
  by second. It survived the withdrawal of the consent, the deletion of the account and the erasure after 90 days,
  because none of them touched `appointments`.
- Beside it: `invitations._id` was the id ms-notifications stores next to the donor (`notification.source`), and
  `invitations.endedAt` the instant of the delivery, which ms-notifications also has.

## Decision

### 1. The decision is kept, never the instant
Whether an appointment counts for a campaign is decided when its booking is processed, with the instant the event
carries, and only the answer is stored: the invitation and the campaign, or nothing. No instant of a booking, a
cancellation or a donation is written anywhere.

The events still arrive in any order and more than once, so "first booked" cannot be "the first to arrive". The
versions of one appointment grow with time, so the first booking is the one with the lowest version
(`bookedVersion`); a booking with a lower version that arrives later decides again, with its own instant. The state is
the one of the highest version, and a donation is final, as before (ADR-057). Every order of arrival gives the same
totals, including a cancellation or a donation before the booking and a move before the booking it moved
(`AppointmentTrackTest`, `AppointmentResultsIT`, `AppointmentOrderIT`).

### 2. Nothing else may tell the time
- An `appointments` document holds no date and no id made by MongoDB (an `ObjectId` carries its second): its `_id` is
  the keyed hash of the appointment, or a random UUID for a tally.
- `appointments` is a **clustered collection**: MongoDB stores it by `_id`, so not even the natural order of the
  collection says which event arrived first.
- An event of an appointment writes to `appointments` and to the inbox, and nowhere else: the campaign keeps its
  `version` and its dates. The inbox row is the same for a donor who was invited and for one who was not, and so is
  the log line (`AppointmentPrivacyIT`).
- The metrics of the MongoDB driver are off in this service (`management.metrics.mongodb.command.enabled: false`).
  They count the commands by collection, and a write to `appointments` happens only for an invited donor: the series
  would say, to the scrape interval, when one of them booked. No span names a MongoDB command either.

### 3. Forgetting a donor includes the appointments; the totals stay
A followed appointment keeps the key of its donor (the same keyed hash the invitations use) so that it can be found.
When the donor withdraws `COMMUNICATIONS` or `DATA_PROCESSING` (which is what deleting the account does), and 90 days
after a campaign ended, each of those documents that counts becomes an anonymous **tally** (a random id, the state,
the invitation, the campaign) and each one that counts for nothing is deleted. The totals of the campaign are the same
before and after. Nothing says any more which appointment it was nor whose.

### 4. The id of an invitation that travels does not stay
An invitation is stored under a private random id that never leaves the database; appointments refer to that one. The
id of the command to ms-notifications is the member `publicId`. It is set to null when the outcome arrives, and by the
purge job for every invitation that is 24 hours old (`yawar.campaigns.invitations.id-retention`, PT24H at most). No
instant of the outcome is kept.

### 5. What was already stored is cleaned at the start
`StoredDataMigration` runs before any listener: it moves `appointments` to a clustered collection without `bookedAt`,
gives every invitation its private id and drops `endedAt`. It can be interrupted and repeated. Upgrade with one
replica first.

## Consequences
- An invitation whose outcome did not arrive in 24 hours stays `PENDING` for ever: the outcome that arrives later can no
  longer be matched. Its campaign shows it as pending.
- Forgetting freezes what was counted. A cancellation that arrives after its donor was forgotten is not taken back,
  and one that arrived before is: the total depends on that order. It is the price of keeping nothing of the donor.
- An event of an appointment that was on its way during the upgrade may miss an older cancellation, because the old
  documents that counted for no campaign are dropped.
- One more index (`publicId`, partial and unique) and two on `appointments` (`donorKey`, `relatedCampaignId`).

## Accepted by the owner
- **The outbox holds a donor id for 30 to 40 minutes.** The command `notifications.send-invitation` names the donor
  and the invitation, and during that time `campaigns_db` alone joins donor and campaign. It is inside the hour
  ADR-057 allows, and the purge deletes it.
- **The ledger joins a donation, its unit and the blood type of the unit.** That is the purpose of traceability (vein
  to vein), it has nothing to do with campaigns, and only the auditor and the administrator read the ledger.
- **What needs direct access to the databases.** Two of the points below are out of reach of every role of the
  application, and the owner accepts them as they are: the oplog of MongoDB (point 3) and the id of the invitation
  that `notifications_db` keeps in each message (point 4). Who can read those databases directly is an operator of
  the cluster, already trusted with every database of the system.

## What is still exposed
1. **Counting.** A campaign says how many invited donors booked. If the ledger has exactly that many donors booking
   between the launch and the end of the campaign, all of them were invited, whatever is stored. On the test stack,
   where a campaign lasts minutes and one donor books, that is 15 of the 21. With real campaigns (14 days, every point)
   the invited are hidden among everybody who books. To count this way somebody needs the ledger and the totals. The
   two roles that read the ledger, the auditor and the administrator, get no total between 1 and 4 from the service:
   neither in the results nor in `audience.total`, in any answer with a campaign, and with several roles the strictest
   rule wins. Recruitment gets the numbers and does not read the ledger. From 5 on the numbers are exact for all, and
   they are still in the database.
2. **Versions.** `version` and `bookedVersion` are small numbers, equal for almost every appointment. One that was
   moved or cancelled several times has rarer ones, which narrow the candidates in the ledger. A tally has none.
3. **The oplog of MongoDB** (`local.oplog.rs`) keeps the wall-clock time of every write while it retains it. It is
   outside `campaigns_db`, and only a cluster administrator reads it; the account of the service cannot. Accepted
   by the owner (see above).
4. **ms-notifications knows who was invited and when.** With `notifications_db` and the launch time and blood type of
   a campaign, donor and campaign are joined by time whatever id is deleted here. Deleting the id only removes the
   exact join. It needs direct access to `notifications_db`. Accepted by the owner (see above).
5. **The traces.** A span of the consumer lasts a little longer when it writes; nothing names a donor, a campaign or
   the collection.
