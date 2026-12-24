# ADR-055: ms-notifications: who is told what, the contact directory, consent, and one bot of its own

- Status: Proposed (local draft)
- Date: 2026-12-23
- Related: YAW-386 to YAW-392, YAW-396, YAW-261; C-02, C-05; ADR-006, ADR-047, ADR-052, ADR-053; YAW-DOC-07 §7.3.6, §9.5

## Context
The donors have to know that their appointment is booked, moved or cancelled, and the staff that something needs them.
Nobody may ask another service for an address (C-02), the events carry only ids, and an address or a Telegram chat is
personal data. n8n already sends two messages of the platform.

## Decision

### 1. The split with n8n
n8n keeps its two messages: the cold-chain alert and the new donor. ms-notifications does not listen to `coldchain.*`.
Everything that depends on a preference, a consent or the inbox belongs to ms-notifications.

### 2. The service that writes to people keeps how to reach them
- The email comes from the claims `email` and `email_verified` of the token of the donor, in any of their requests. It is
  never accepted in a body, and an address that Keycloak did not verify is not used.
- `userId` joins the token with the `donorId` of the events. It comes in `donors.donor.registered` and
  `donors.eligibility.changed` (ADR-052). While it is unknown nothing is stored, and the next request tries again.
- Both are encrypted with AES-GCM and a key of this service. Losing the key loses the contacts, not the donors: they come
  back with the next sign-in and the next link.
- A donor who never opened the app since this service exists has no address. Their messages wait in the inbox.

### 3. Telegram is linked by the donor
A bot cannot write to a phone number: the person has to start the chat. The app shows a link with a code of one use, valid
for 10 minutes and stored as a hash; a used, expired or foreign code answers the same. One replica reads the bot by long
polling under an advisory lock, so there is no public route to protect. The bot is not the one of n8n: two readers of one
bot take the messages from each other. Without a token the service starts and offers email only.

### 4. The inbox first, then the channel
An event writes the message in the inbox and, for a donor with an address, a pending delivery, in one transaction with
its `inbox` row. The sending happens later, outside the transaction, so a provider that fails delays nobody. If Telegram
keeps failing the message goes by email; when the tries end it is FAILED and is still in the inbox. `PUSH` is only a
preference today and falls back to email.

**At least once.** The provider can accept a message and the answer be lost. The message is then sent again: a repeated
reminder is better than none.

### 5. Consent
The messages about an appointment are part of the service the donor asked for. "You can donate again" is not, and needs
`COMMUNICATIONS`; unknown counts as not given. Both are checked again just before sending. When `DATA_PROCESSING` is
revoked or the account is deleted, the contact, the inbox and what was pending are deleted, and a late event does not bring
the donor back.

### 6. The reminder is a projection
`appointment` keeps the last version of each appointment until a week after it. A reminder is due 24 hours before (at
09:00 of the day before if the event has no hour), once per version, and never after the appointment began, also after an
outage.

### 7. Real time is only a shortcut
`/ws` sends what the inbox already has, so a client without it loses nothing and nothing is replayed. The token travels in
the first frame, never in the URL. What a connection receives is read again from the inbox with the audiences of its token:
the change that goes from one replica to the others by Redis has ids and no text. Without Redis, only the connections of the
replica that wrote the message hear of it. A connection ends with its token.

**For the edge (YAW-261):** an Amazon API Gateway HTTP API does not carry WebSocket. `/ws` stays on the host of the load
balancer, as an HTTPRoute of the public listener to ms-notifications, and the client gets that address on its own.

## Alternatives
- **Ask ms-donors for the address**: REST between services (C-02), and the profile has no email: it is in Keycloak.
- **Put the address in the events**: it would stay in the outbox, in the queues and in the ledger of ms-traceability.
- **A webhook for the bot**: a public route and a secret more, to receive a few messages a day.
- **Exactly once**: neither Telegram nor SMTP offers a key to repeat a request safely.

## Consequences
- (+) The text of a message, its address and its result are in one place, and the log of deliveries has no address.
- (−) The donors that existed before this service are unknown to it until ms-donors publishes them again (README, "Donors
  that already exist").
- (−) An email changed in Keycloak is used from the next request of the donor on, not before.
- **To confirm**: `userId` in the events, as in ADR-052, and the legal basis of the messages of service.
