# ADR-056: asking a donor to contact the blood bank, and a restricted retention that is off

- Status: Proposed (local draft). **The retention must not be switched on yet**: see "Pending"
- Date: 2026-12-23
- Amends: ADR-047 (deletion of the account), only while the retention is on
- Related: YAW-397; ADR-055; LOPDP art. 18 (numerals 2, 8 and 9), 30 and 31

## Context
Sometimes the blood bank has to speak with somebody who donated. The administrator knows a `donorId`, from the chain of a
unit, and nothing else, and must not learn more. A message that says why would tell a health matter to whoever looks at
the phone. And a donor may have deleted the account: ADR-047 then leaves no address anywhere.

## Decision

### 1. A fixed text that never says why
Only an administrator can ask. The donor receives "Comunícate con el banco de sangre" and the contact data of the bank, by
their channel and in the inbox. There is no free text and no reason: not in the subject, in the preview, in the API or in
the database. It does not depend on `COMMUNICATIONS`, which is for campaigns. Who asked and when is stored, with an
`Idempotency-Key`, so a repeated click sends nothing. The administrator never sees the address.

### 2. After a deletion, by default, nothing
`yawar.notifications.lookback.retention-enabled` is `false`. The deletion is total, as ADR-047 says, and a request answers
`409 donor-not-reachable`. What had been kept while it was on is deleted when it is switched off.

### 3. If it is switched on
- Only the contact of who has a recorded donation outlives the account.
- It moves to `retained_contact`, encrypted with another key (`NOTIFICATIONS_LOOKBACK_KEY`). The service does not start
  with the key of the contacts there.
- Only these requests read it. Every other message to that person is still impossible.
- Each use is recorded in `retained_contact_use`: the request, who and when.
- It is deleted when `retention-period` ends, and is not used from that moment, also if the job is late. The period has no
  default: on and without a period, the service does not start.

## Legal references
The LOPDP allows exceptions to the deletion in its art. 18 (numerals 2, 8 and 9), and arts. 30 and 31 rule the
processing of health data. This ADR cites them as the place to look; it does not state that they cover this case.

## Pending, before anybody switches it on
1. The **legal basis**, confirmed by who is responsible for data protection.
2. The **period**.
3. The **texts of the deletion screen**: today the web app tells the donor that everything is deleted, which would no longer
   be true.
4. The answer to a request of access of somebody without an account.

## Alternatives
- **A free text**: sooner or later it would say why.
- **Keep the contact of every donor**: more data than the purpose needs (LOPDP art. 10 e).
- **Mark the row of the directory as restricted**: one query without the condition would use it for anything.

## Consequences
- (+) What is delivered changes nothing in the rights of ADR-047.
- (−) Without the retention, somebody who deleted the account cannot be reached.
- (−) A donation recorded before this service existed is unknown to it, so its donor is not kept either.
