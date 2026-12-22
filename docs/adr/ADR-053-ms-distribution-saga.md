# ADR-053: ms-distribution: dispatch saga, priority before the outbox, hospital from the claim `site`

- Status: Proposed (local draft)
- Date: 2026-12-18
- Related: YAW-297, YAW-298, YAW-274, YAW-257, YAW-261; HU-21; RF-24, RF-25, RN-05, RN-06, RNF-06, RNF-07; C-02, C-05, C-06, C-09; YAW-DOC-07 §7.3.4, §9.5, §10.1

## Context
A hospital asks for blood and ms-inventory owns the units. The two services only exchange messages (C-02), and any of them
can be late, repeated or refused. ms-inventory already fixed its contract: four commands, their answers and a table of
rejection codes with the compensation it expects. Three questions were open:

- `inventory.commands` is a FIFO queue with a single active consumer, but an EMERGENCY must not wait behind ROUTINE requests.
- When does the time of a step start, if a request may wait for its turn first?
- No token carries a hospital id, and a hospital may only see its own requests.

## Decision

### 1. One aggregate keeps the state of the saga
`DistributionRequest` holds the status, the step that waits for an answer, the attempts and the current `reservationId`.
Each command goes to the outbox in the transaction of the change. An answer counts only when it names the current
reservation; every attempt uses a new one. The compensations follow the table of ms-inventory code by code. Units that are
lost are reserved again up to a configurable number of attempts (3); then the request is FAILED, visible to logistics. A
reservation that ran out (30 minutes, ms-inventory) is nobody's failure: it is asked again and gives its attempt back. But
after 4 in a row (configurable) without a dispatch nobody attends the request: it is FAILED with `RESERVATION_ABANDONED` and
released. The answers of the API mark the reservations with less than 5 minutes left.

The saga is orchestrated by ms-distribution, as in YAW-DOC-07: it keeps the state and sends every command, and ms-inventory
only answers. The table `saga` of that document is folded into `distribution_request`, because there is exactly one saga per
request.

### 2. Priority is applied before the outbox
A job sends the reserves by effective priority: EMERGENCY, URGENT, ROUTINE, then age, and one level more for every 15
minutes of waiting. It keeps at most 5 reservations without an answer, because what is already in the queue cannot be
overtaken. One replica at a time (advisory lock), rows taken with `FOR UPDATE SKIP LOCKED`, every 500 ms.

### 3. The timeout counts from the publication
A step expires 5 minutes after `outbox.published_at` of its command, by the clock of the database. A command that has not
left never expires. RESERVE and DISPATCH end REJECTED with an `inventory.release`. DELIVER does not: the units are already
at the hospital, so logistics can confirm again. Units that had left after all bring the request back as DISPATCHED.

### 4. The hospital is the claim `site`
Keycloak fills `site` from the attribute `physicalDeliveryOfficeName` of the Active Directory. It is stored as
`hospitalCode` (text, not an id), exactly as it comes, and read only for the role `hospital`. Without it: 403
`hospital-site-missing`; in another format: 403 `hospital-site-invalid`. A request of another hospital is a 404. YAW-257
will use the same criterion.

Logistics can register a request on behalf of a hospital (RF-25): only that role names `hospitalCode` in the body, in the
format of `site`, and the history keeps who did it. A hospital that names another one gets 403 `hospital-not-allowed`. While there is no catalogue of hospitals (RF-24), the code must be in a list
of the configuration (`yawar.distribution.hospitals`); otherwise 400 `invalid-request` with the code `unknown-hospital`. The
catalogue will replace the list behind the port `KnownHospitals`.

### 5. Every status change is an event
`distribution.request.created`, `.reserved`, `.dispatched`, `.delivered`, `.rejected`, `.cancelled` and `.failed` go to
`yawar.events` through the outbox, in the transaction of the change. They carry the hospital (an institution) and the
reason, never the person who acted. Going back to PENDING is internal to the saga and is not published, so
`.reserved` can be repeated for a request: consumers deduplicate it by (`requestId`, `reservationId`).

## Alternatives
- **Priority queue of RabbitMQ (`x-max-priority`)**: discarded. The queue belongs to ms-inventory, which needs a quorum queue
  with a single active consumer; the change would be its decision, and it has no aging.
- **Send every reserve at once**: simpler, but the order of the queue would be the order of creation.
- **Timeout from the creation of the request**: a busy hour or a broker that is down would reject requests nobody tried to
  serve.
- **A hospital id in the token or a Keycloak group per hospital**: needs a change of the realm and of the directory; `site`
  already exists and identifies the hospital.
- **Read the stock over REST before reserving**: forbidden by C-02, and the answer would be old when the reserve arrives.

## Consequences
- (+) An EMERGENCY overtakes every request that has not been sent. Measured with 60 ROUTINE ahead and 100 ms per command in
  ms-inventory: between 467 and 714 ms until it was reserved.
- (+) No unit stays held by a request that was given up, also when ms-inventory was down meanwhile (`DispatchSagaIT`).
- (−) At most 5 reservations in flight limits the throughput. It is configurable.
- (−) Up to 500 ms are added to every request.
- (−) A request that nobody attends keeps its units from others for up to 4 reservations (about two hours) before it is
  FAILED. The hospital has to ask again.
- (−) A new hospital needs a change of the configuration until the catalogue exists (RF-24).
- (−) Hospital accounts that do not come from the Active Directory have no `site` and cannot work until an administrator adds
  it. Renaming a site separates the hospital from its earlier requests.
- Open: no service consumes the events of the requests yet; until one does, the relay logs them as sent without a subscriber.

## Documents to update
The Word files are not changed by this ADR.

| Document | Section | Change |
|---|---|---|
| YAW-DOC-07 | §7.3.4 (ms-distribution, published events) | RequestUnfulfilled → RequestRejected, RequestCancelled and RequestFailed; RequestFailed includes the reason `RESERVATION_ABANDONED` |
| YAW-DOC-07 | §8.4 (event catalogue) | The same three events instead of RequestUnfulfilled, with `RESERVATION_ABANDONED` among the reasons of RequestFailed |
