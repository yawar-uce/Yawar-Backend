# ADR-057: ms-campaigns: MongoDB, the audience by command, donors behind a keyed hash, launch by a person

- Status: Proposed (local draft; the service is off in every environment)
- Date: 2026-12-24
- Related: YAW-406 to YAW-412; YAW-DOC-07 §7.3.7 (EP-06); ADR-020 (no REST between services), ADR-054, ADR-055; LOPDP
  art. 10 (minimization) and 26 (health data)

## Context
A campaign asks the donors of one blood type to come. So "this person was invited by that campaign" tells the blood type
of that person, which is health data and belongs to ms-donors alone. The service has to invite people without learning
who they are for longer than it takes, without telling anybody else, and without writing to somebody who said no.

## Decision

### 1. MongoDB, with the outbox and the inbox of the platform
The documentation gives this service MongoDB. A campaign is one document that changes shape with its origin (by hand,
stock alert, forecast). The guarantees are kept in the database, as everywhere else: one open campaign per blood type and
point is a partial unique index; one invitation per donor every 30 days is the unique `_id` of `contacts`, deleted by a
TTL index; a page of a launch is one transaction. Transactions need a replica set, so MongoDB runs as a replica set of
one node. The outbox, its relay and the idempotent inbox are `yawar-platform-mongo`, with the envelope of
`yawar-platform`. The service has no JDBC on its classpath.

### 2. The audience is asked by command and answered to one queue, never published as an event
ms-campaigns sends `donors.resolve-audience` to ms-donors. The answer, `campaigns.audience-resolved`, goes to the queue
of ms-campaigns on `yawar.commands` (direct): first a number, and at the launch the ids in pages of 200. An event on
`yawar.events` would reach every service bound to the prefix, the ledger and the history in Kafka, and stay there: a
list of the donors of a blood type. A command has one reader. ms-donors decrypts the type in memory, and both services
delete the published rows that carry ids from their outbox within the hour.

### 3. No donor id at rest: a keyed hash
What is stored about a donor is `HMAC-SHA256(donorId)` with `CAMPAIGNS_CONTACT_KEY`, a secret of this service alone. It
is enough to count, to avoid a second invitation and to attribute an appointment. Somebody with the database and without
the key cannot go back to a person, and cannot test a known `donorId` either. The id travels only in
`notifications.send-invitation`, which names the invitation and the donor and nothing of the campaign, in a conversation
of its own: a new `correlationId` and no `causationId`. ms-notifications never learns the campaign; its answer names the
invitation and never the donor, and an invitation publishes no event. The events of a campaign carry its blood type and
no donor. With the whole ledger nobody joins the two by an id (`CampaignLedgerJoinIT`); the join by the instant of a
booking that the first version allowed is closed by ADR-059. The key cannot be rotated without
losing the 30 days of memory; it is kept by the secrets script like the key of the blood type.

Totals from 1 to 4 are shown as "a few" to who is not staff of recruitment, and always in `campaigns.campaign.closed`.
The keys are erased 90 days after a campaign ends.

### 4. A person launches
An alert of stock or a forecast only opens a draft. Recruitment reads the number, chooses a fixed template and launches.
`yawar.campaigns.auto-launch` exists, is off, has a ceiling of 200 donors, and never applies to a draft born from
fictitious data (`demo`). A message to hundreds of people about their health is not a decision for a job.

### 5. Who owns "no more"
- The consent `COMMUNICATIONS` lives in ms-donors. Without it a donor is in no audience. Its revocation is an event, and
  ms-campaigns then forgets the key of that donor.
- The switch "no invitations of campaigns" lives in ms-notifications (`campaignInvitations` in the settings), with the
  link of the mail (`POST /api/v1/notifications/campaigns/unsubscribe`, public, one-time code). It stops the invitations
  and leaves the messages of the appointments and the consent as they are.
- ms-notifications checks both just before it sends, so a withdrawal between the launch and the sending is respected.
  ms-campaigns keeps no list of who said no: it only learns that an invitation was not sent, not why for a person.

## Consequences
- One more engine to run: MongoDB with a volume (2 Gi) and about 0.5 GB of memory, a StatefulSet in the chart. It is
  rendered only with the service.
- A lost `CAMPAIGNS_CONTACT_KEY` means donors can be invited twice within 30 days, once.
- The results are counts with a delay of seconds. A booking is attributed to the latest invitation the donor
  received before it, while the keys exist; a donation without a booking is not counted.
- Per-address limits of the public route need the address of the client, which the API Gateway now forwards.

## Pending
- The service is `enabled: false` in the chart and no environment runs it. Nothing was applied in AWS.
- With the Edge API (ADR-051), its routes need their rows in `edge/routes.yaml` (list in `ms-campaigns/README.md`).
- The legal basis of the 90 days and of the masking below 5 was not reviewed by anybody but the author.
