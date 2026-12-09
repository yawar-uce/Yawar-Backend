# ADR-047: LOPDP rights endpoints: data download and account deletion by anonymization

- Status: Accepted
- Date: 2026-12-08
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
     with a federation link, a staff role or without `donor` there. If Keycloak cannot be asked, the answer is
     `503 identity-unavailable` and nothing changes.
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
     `DATA_PROCESSING` last so that it carries the highest. The open blood type correction is closed without a member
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
  values; published rows are purged by yawar-platform. The inbox holds event ids only.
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
  the only place that keeps the `sub`, is removed then. A retry first checks again that the account may be deleted.
- **Meanwhile** no sign-in of that `sub` gets a new profile (410).
- **Audit.** A failed first attempt and its later completion or refusal are rows of `profile_audit` with the nil UUID
  as actor and no values. An account that never had a profile has no donor to audit; only the log says it is pending.
- **Deleted:** the whole user with its Google link. The Google account is not touched, and signing in with Google again
  creates a new, empty account.
- **Service account.** The confidential client `ms-donors` holds no `realm-management` role. With fine-grained admin
  permissions it may only `view` and `manage` users (`deploy/keycloak/import.sh`: keycloak-config-cli cannot declare
  it). It cannot map roles, change group membership, impersonate or configure the realm. Its secret is
  `DONORS_KEYCLOAK_CLIENT_SECRET`.
- **Realms:** `delete_account` is disabled and `delete-account` left the default roles. The AD `staff roles` mapper
  stays `LDAP_ONLY` and the AD bind account read-only.

### Risk accepted: a leaked client secret
Keycloak permissions cannot target "users with the role donor and no federation link"; the guards live in ms-donors and
do not protect the secret itself. Whoever holds it, and can reach the token and Admin APIs, can read, create, change
and delete users of the realm: set the password or email of local accounts and **link an external identity to any
account, Active Directory staff included, then sign in as them with their roles** (verified with an `administrator`).
It can also disable accounts and remove their credentials. Keycloak serves both APIs on the public host. On any
suspicion rotate the secret, **and** check identity links, credentials, emails and open sessions: rotating undoes
nothing. The realms record no admin events, so what was done with the secret leaves no trace there. Possible
follow-ups, none tested here: deny `manage` on a group that holds the AD accounts; refuse Google sign-in to accounts
without `donor`; record admin events.
