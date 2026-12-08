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
Identity (email, password, names) lives in Keycloak, ms-donors holds the donor data, and ms-donors cannot call
Keycloak (C-02, ADR-046). Unit traceability must survive a deletion (HU-05 scenario 1).

## Decision
Two operations are added outside the documented 27, both for the role `donor` and only on the caller's own data (the
profile is found by the token's `sub`).

1. **Download, `GET /api/v1/donors/me/export`** (implemented). A JSON file with the profile (blood type decrypted for
   its owner), every consent, the profile changes with their previous values, the blood type correction requests and
   the account email and name taken from the token. A change made by staff says `STAFF`, never who. Sent with
   `Cache-Control: no-store` and `Content-Disposition: attachment`.
2. **Deletion, `DELETE /api/v1/donors/me`** (implemented), answers 204 and is idempotent:
   - Only donor accounts can be deleted, never Active Directory accounts: ms-donors refuses a token that carries a
     staff role, and Keycloak self-deletion is not offered to federated users.
   - The request carries the email the donor types, so a single click does not delete an account. It is compared with
     the token's `email` ignoring case and surrounding spaces. A mismatch, or a token without email, gets a 422 that
     never contains the account's email, and nothing changes.
   - It is immediate and irreversible, and Keycloak asks the donor to authenticate again before deleting the account.
   - ms-donors anonymizes at once: personal and health data and the link to the account are removed. The donation
     history is kept under the donor id, which no longer identifies anyone.
   - The audit keeps its rows (which field changed and when) without the values. Rows written by the donor get an
     actor that does not identify them; rows written by staff keep the staff actor (RNF-03).
   - The Keycloak account is deleted by the donor through Keycloak's own account self-service. ms-donors gets **no
     Keycloak administrator credentials** and calls no one (C-02, ADR-046).
   - One transaction that locks the donor first. The donor id stays; `user_id` becomes a random UUID, the personal and
     health columns become NULL, `anonymized_at` is set (and a constraint keeps those columns empty from then on).
     Every active consent is revoked and published as its own `donors.consent.revoked` with its own newer version,
     `DATA_PROCESSING` last so that it carries the highest. The open blood type correction is closed without a member
     of staff. Audit rows written by the donor get the nil UUID as actor. `last_donation` stays. A lock that cannot be
     taken or a deadlock answers 409 and nothing is deleted.
   - The anonymized donor is nobody's profile: every other operation answers as for an unknown donor (404), including
     the staff confirmation of the blood type.
   - Until the Keycloak account is gone its tokens are still valid. ms-donors remembers a SHA-256 of the `sub` with the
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
- Deletion spans two systems without a distributed transaction. Anonymizing first means the data is gone even if the
  Keycloak step is not finished.
- The clients' tokens must carry `auth_time` (Keycloak's `basic` client scope); without it a deleted account cannot
  come back until the claim is there. The client ends the session right after the 204. Keycloak asks the donor to sign
  in again before `delete_account`: if the donor then cancels, that sign-in is newer than the deletion, so the client
  must log out **without calling the API**, or an empty profile is created.
- The realm configuration offers account self-deletion without granting it to federated users; it is a change of the
  Keycloak configuration, outside ms-donors (see "Keycloak configuration" below).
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

## Keycloak configuration (YAW-41)
Deleting removes the whole Keycloak user, with its Google link; the Google account is not touched, and signing in with
Google again creates a new, empty account. For an account without password the new sign-in goes through Google, which
may not ask for a password; the typed email is the confirmation.
- The realms enable Keycloak's `delete_account` action and add the account role `delete-account` to the default roles.
- The AD `staff roles` mapper is `LDAP_ONLY` instead of `READ_ONLY`: the realm roles of an AD account come only from its
  AD groups, so it gets none of the default roles (not `delete-account`, not `donor`). Staff tokens no longer carry
  `donor`, and AD accounts have no account console.
- The AD bind account must stay read-only: it is what keeps Keycloak from writing role changes to AD.
- Not covered: `delete-account` granted by hand to an AD account (directly or through a group), and accounts created in
  Keycloak and given a staff role, which keep the default roles unless these are removed.
