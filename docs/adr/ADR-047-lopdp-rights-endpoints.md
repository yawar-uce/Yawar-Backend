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
2. **Deletion, `DELETE /api/v1/donors/me`** (later change, not implemented yet):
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

## Consequences
- The edge surface grows from 27 documented operations; YAW-DOC must list both when it is next revised.
- The export holds only what ms-donors stores plus two token claims. Data of other services (appointments, donations,
  notifications) is not in it; a service that comes to hold donor data has to add its own part to the right of access.
  The same applies to a new table of ms-donors, including the `last_donation` projection once it is fed.
- Reading one's own data is not a `PersonalDataAccessed` case: RF-51 covers reads by staff.
- The downloaded file contains health data and leaves the platform's protection: the donor is responsible for it.
- Deletion spans two systems without a distributed transaction. Anonymizing first means the data is gone even if the
  Keycloak step is not finished; but while the account exists, `GET /donors/me` would create a new empty profile from
  the consent claim (ADR-046). The change that implements deletion must handle this.
- The realm configuration does not offer account self-deletion today; the same change has to enable it without
  granting it to federated users, so it cannot simply be added to the default roles.
- Anonymization cannot be undone.
