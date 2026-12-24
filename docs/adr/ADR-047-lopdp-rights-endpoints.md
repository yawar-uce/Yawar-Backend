# ADR-047: LOPDP rights endpoints: data download and account deletion by anonymization

- Status: Accepted
- Date: 2026-12-08
- Amended by: ADR-056 (proposed, off): the contact of a donor in ms-notifications after the deletion
- Related: YAW-41; HU-05, RF-17, RF-51, RNF-02, RNF-03; C-02; ADR-046; LOPDP art. 10 e), 13, 15, 17, 18

## Context
HU-05 and RF-17 give the donor the right to see, download and delete their data. The Ecuadorian data protection law
(Ley Orgánica de Protección de Datos Personales, LOPDP, Registro Oficial Suplemento 459, 26 May 2021) grants the right
of access (art. 13), deletion (art. 15) and portability (art. 17), with the exceptions of art. 18, and requires data to
be limited to what the purpose strictly needs (art. 10 e, data minimization). The documented REST surface of 27
operations has `GET` and `PUT /donors/me` and `POST /donors/me/consents` for ms-donors: neither download nor deletion.
Identity (email, password, names) lives in Keycloak and ms-donors holds the donor data. C-02 forbids HTTP between
Yawar microservices; Keycloak is not one of them. Unit traceability must survive a deletion (HU-05 scenario 1).

## Decision
Two operations are added outside the documented 27, both for the role `donor` and only on the caller's own data (the
profile is found by the token's `sub`).

1. **Download, `GET /api/v1/donors/me/export`** (implemented). A JSON file with the profile (blood type decrypted for
   its owner), every consent, the profile changes with their previous values, the blood type correction requests and
   the account email and name taken from the token. A change made by staff says `STAFF`, never who. Sent with
   `Cache-Control: no-store` and `Content-Disposition: attachment`.
2. **Deletion, `DELETE /api/v1/donors/me`** (implemented), answers 204 and is idempotent:
   - Only donor accounts can be deleted, never Active Directory accounts: ms-donors refuses a token that carries a
     staff role (403), and before changing anything asks Keycloak, refusing (`403 account-not-deletable`) an account
     with a federation link, a staff role, without `donor` or that Keycloak does not let it manage. If Keycloak cannot
     be asked, the answer is `503 identity-unavailable` and nothing changes.
   - The request carries the email the donor types, so a single click does not delete an account. It is compared with
     the token's `email` ignoring case and surrounding spaces. A mismatch, or a token without email, gets a 422 that
     never contains the account's email, and nothing changes.
   - It is immediate and irreversible. The donor does not sign in again: the typed email is the confirmation.
   - ms-donors anonymizes at once: personal and health data and the link to the account are removed. The donation
     history is kept under the donor id, which no longer identifies anyone.
   - The audit keeps its rows (which field changed and when) without the values. Rows written by the donor get an
     actor that does not identify them; rows written by staff keep the staff actor (RNF-03).
   - ms-donors deletes the Keycloak account with the Admin API (see "Keycloak account" below). The only id it sends
     is the `sub` of the validated token.
   - One transaction that locks the donor first. The donor id stays; `user_id` becomes a random UUID, the personal and
     health columns become NULL, `anonymized_at` is set (and a constraint keeps those columns empty from then on).
     Every active consent is revoked and published as its own `donors.consent.revoked` with its own newer version,
     `DATA_PROCESSING` last so that it carries the highest (amended by ADR-052: the anonymization snapshot
     `donors.eligibility.changed` is published after the revocations and carries the final version, so the revocation
     of `DATA_PROCESSING` is second highest). The open blood type correction is closed without a member
     of staff. Audit rows written by the donor get the nil UUID as actor. `last_donation` stays. A lock that cannot be
     taken or a deadlock answers 409 and nothing is deleted.
   - The anonymized donor is nobody's profile: every other operation answers as for an unknown donor (404), including
     the staff confirmation of the blood type.
   - Access tokens issued before the deletion stay valid until they expire. ms-donors remembers a SHA-256 of the `sub` with the
     deletion time (`deleted_account`, no donor id; a repeated request moves the time forward) and `GET /donors/me`
     answers `410 account-deleted`, creating nothing, for a token whose `auth_time` (when the person signed in, kept by
     a refresh) is not after that time. A token without `auth_time` gets the same answer: `iat` is not a substitute,
     because a refresh renews it. A later sign-in may create a new, empty profile that is not linked to the anonymized
     one.

## Consequences
- The edge surface grows from 27 documented operations; YAW-DOC must list both when it is next revised.
- The export holds only what ms-donors stores plus two token claims. Data of other services (appointments, donations,
  notifications) is not in it; a service that comes to hold donor data has to add its own part to the right of access.
  The same applies to a new table of ms-donors, including the `last_donation` projection once it is fed.
- Reading one's own data is not a `PersonalDataAccessed` case: RF-51 covers reads by staff.
- The downloaded file contains health data and leaves the platform's protection: the donor is responsible for it.
- Deletion spans two systems without a distributed transaction. Anonymizing first means the data is gone even if
  Keycloak fails afterwards; the account is removed by the retries.
- The clients' tokens must carry `auth_time` (Keycloak's `basic` client scope); without it a deleted account cannot
  come back until the claim is there. The client ends the session right after the 204.
- While a Keycloak deletion is pending, `donors_db` holds the `sub` next to the anonymized donor id.
- Known limit: `deleted_account` is pseudonymous, not unlinkable. Its time matches `donor.anonymized_at` and
  `consent.revoked_at`, so whoever knows the old `sub` and reads the database can tell that the account was deleted and
  find the donor id. The rows are not purged.
- The outbox keeps its events: donor id, purposes, dates, field names, registration source and test flag, no personal
  values; published rows are purged by yawar-platform. The inbox holds event ids only. Amended by ADR-052: the
  `donors.eligibility.changed` events carry the opaque Keycloak `sub` as `userId` (pending confirmation by the product
  owner), so the outbox can hold it until the anonymization overwrites it with null in the rows of that donor.
- Database backups taken before a deletion still hold the data; restoring one brings the account back.
- Services that come to hold donor data (appointments, notifications, campaigns) must erase their own part on
  `donors.consent.revoked` of `DATA_PROCESSING`, and the future consumer of `DonationRecorded` must accept a donation of
  an anonymized donor.
- Anonymization cannot be undone.

## Keycloak account (YAW-41)
The first version let the donor delete the account in Keycloak (`kc_action=delete_account`). Keycloak asks to sign in
again there, and choosing another Google account at that point deleted that other account. **This reverses the earlier
decision that ms-donors never calls Keycloak.** ADR-046 stands: consent still reaches ms-donors only in the token. The
call to Keycloak is an external adapter (timeout and circuit breaker), not REST between services (C-02).

- **After the commit.** The anonymization writes `pending_keycloak_deletion` in its transaction. The deletion is
  attempted right away off the request thread (the caller gets 204 without waiting), then retried by a schedule (30 s
  doubling, one hour at most, without limit). Replicas claim rows with `SKIP LOCKED`. A 404 counts as done. The row,
  the only place that keeps the `sub`, is removed then. A retry first checks again that the account is a donor's: not federated, not staff.
- **Meanwhile** no sign-in of that `sub` gets a new profile (410).
- **Audit.** A failed first attempt and its later completion or refusal are rows of `profile_audit` with the nil UUID
  as actor and no values. An account that never had a profile has no donor to audit; only the log says it is pending.
- **Deleted:** the whole user with its Google link. The Google account is not touched, and signing in with Google again
  creates a new, empty account.
- **Service account.** The confidential client `ms-donors` holds no `realm-management` role; its secret is
  `DONORS_KEYCLOAK_CLIENT_SECRET`. What it may do is set with fine-grained admin permissions, see below.
- **Realms:** `delete_account` is disabled and `delete-account` left the default roles. The AD `staff roles` mapper
  stays `LDAP_ONLY` and the AD bind account read-only.

### What the service account reaches
The first permission (`view` and `manage` on all users) let a leaked secret link an external identity to an Active
Directory administrator and sign in with that role. `manage` on all users also covers realm-wide operations: create
accounts, end every session, and unlink every imported AD account (verified), so it is never granted.

| Permission (`import.sh`; keycloak-config-cli cannot declare it) | Effect |
|---|---|
| `view` on all users | the checks before a deletion |
| `manage-members` on the group `yawar-donors` | change and delete donor accounts |
| `manage-members` on the group `yawar-protected`, **negative** | nothing on its members; it wins over the one above |

- **`yawar-donors`** is joined by every account created in Keycloak (sign-up, Google, administrator) through the workflow
  `yawar-join-donors`. Every import also adds whoever is missing (accounts that predate the workflow or that it failed
  on) and takes service accounts out. An AD account is only imported, so it is **never** a member.
- **`yawar-protected`** holds every AD account (a `hardcoded-ldap-group-mapper`, nothing written to AD) and every account
  given a **privileged role**: a staff role, a `GG-YAW-*` role or any `realm-management` role (workflow
  `yawar-protect-staff`; every import adds the holders it missed).
- AD accounts have both barriers on purpose. The mapper's membership is not stored: while AD cannot be reached, Keycloak
  serves the account without it (verified: an identity could be linked and the copy deleted). Not being in
  `yawar-donors`, which does not depend on AD, is what still refuses then.
- A workflow here has **no condition**: Keycloak evaluates one while it imports an AD account and stores it disabled.
- Not a default group for donors: AD imports would join it.

### Risk accepted: a leaked client secret
Whoever holds it, and can reach the token and Admin APIs (Keycloak serves both on the public host), can still:
- **read** every user of the realm, staff included: names, emails, attributes, roles, identity links, sessions;
- on any account of `yawar-donors` outside `yawar-protected`, that is **every donor**: link an external identity or set a
  password and **sign in as that donor, reading their data, health data included**; change the email, disable, remove
  credentials, end sessions, send Keycloak emails and delete the account (which leaves its data in ms-donors).

It cannot create accounts, touch AD or staff accounts, map roles, change groups, impersonate, end other sessions or
configure the realm. On any suspicion rotate the secret **and** check the donors' identity links, credentials, emails
and sessions: rotating undoes nothing, and the realms record no admin events.

**Imports.** `import.sh` first reduces the permission on all users to `view`, so a run that fails never leaves a broader
one. On the first import after the upgrade, deletions answer `403 account-not-deletable` until it has added the donors,
and stay so if it fails: run it again. A deletion already pending is kept and retried; it is given up only if the account
is federated, staff or not a donor. The import lists accounts, and Keycloak asks AD about each AD one it lists: if AD
accepts connections but does not answer, the import fails after minutes; run it again once AD answers.

**Unprotected.** Such an account is a donor to this scheme: a leaked secret can take it over.
- A privilege obtained through a **composite role** other than `GG-YAW-*`, or through the roles of a client other than
  `realm-management`. Neither the workflow nor the import sees it: add the account to `yawar-protected` by hand.
- A privileged role inherited from a **group**: the workflow does not see it. An import fails while a group holds one,
  but the members stay unprotected until the role is given to them or they are added by hand.

**Check the existing accounts** once after the upgrade, since protecting an account undoes nothing done to it before:
in `yawar-protected`, and in whatever the list above leaves out, look for identity links, passwords and emails nobody
expects (an AD account should have no link or Keycloak password). If the secret may have leaked while it had `manage` on
all users, also look for accounts nobody created.

**By hand:**
- Give a privileged role **to the user directly**.
- Do not make an existing donor account staff: identity links or a password set earlier stay. Use a new account, or
  remove its links and credentials first.
- Do not add an AD account to `yawar-donors`, rename or delete the two groups or the workflows.
- An account that stops being privileged stays protected, and cannot delete itself, until removed from
  `yawar-protected`; a pending deletion of it waits too.
- Accounts created by a partial import cannot delete themselves until the next import adds them to `yawar-donors`.
