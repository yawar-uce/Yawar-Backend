# ms-donors

Donor profile, consents (LOPDP) and eligibility — YAW-DOC-07 §7.3.1, EP-01. Spring Boot 4.1, Java 21, port **8081**,
database `donors_db` (PostgreSQL). `GET /donors/me` (HU-01), `PUT /donors/me` (HU-03, HU-04),
`POST /donors/me/consents`, `GET /donors/me/export` and `DELETE /donors/me` (HU-05, YAW-41,
[ADR-047](../docs/adr/ADR-047-lopdp-rights-endpoints.md)) exist.

| Documented | Value |
|---|---|
| Tables | `donor` (blood type as AES-GCM ciphertext + key id, `version` for If-Match), `consent` (one active per purpose), `last_donation` (projection of DonationRecorded), `deleted_account` (hash of the deleted `sub` and when), `outbox`, `inbox` |
| Endpoints | `GET /api/v1/donors/me` · `PUT /api/v1/donors/me` (If-Match) · `POST /api/v1/donors/me/consents` · `GET /api/v1/donors/me/export` · `DELETE /api/v1/donors/me` (ADR-047) |
| Publishes | DonorRegistered, ProfileCompleted, EligibilityChanged, ConsentRevoked (outbox). PersonalDataAccessed is documented but not published yet: no endpoint lets staff read a donor's personal data (ADR-047, ADR-048) |
| Consumes | DonationRecorded (inbox, `BaseConsumer`) |
| Answers | the command `donors.resolve-audience` of ms-campaigns (queue `donors.commands`) with `campaigns.audience-resolved`: how many donors of a blood type may be invited, or their ids in pages of 200. The type is decrypted in memory and never leaves the service; the outbox rows with ids are deleted 30 minutes after their publication (`yawar.donors.audience.*`); rows that cannot be decrypted are counted in the metric `yawar.donors.audience.unreadable` |

## `GET /api/v1/donors/me` (HU-01)
Returns the caller's donor profile (role `donor`; the profile is found by the token's `sub`, never by an id in the
path). The **first call creates it** from the access token: claim `privacy_consent` must be `accepted` (Keycloak
emits a list), otherwise `422 application/problem+json` and nothing is stored. Creation inserts the donor, a
`DATA_PROCESSING` consent (policy version `yawar.privacy.policy-version`, default `2026-1`) and the outbox event
`donors.donor.registered` (IDs only) in one transaction; concurrent first calls create exactly one of each.
The response has `ETag: "<version>"`; `If-None-Match` with it answers `304`. After a deletion of the account, a token
whose sign-in (`auth_time`) is not later than it, or that has no `auth_time`, gets `410 account-deleted` and creates
nothing.
```bash
curl -i http://localhost:8000/api/v1/donors/me -H "Authorization: Bearer $ACCESS_TOKEN"
# 200 {"id":"…","profileComplete":false,"consents":[{"purpose":"DATA_PROCESSING","policyVersion":"2026-1","grantedAt":"…"}]}
curl -i http://localhost:8000/api/v1/donors/me -H "Authorization: Bearer $ACCESS_TOKEN" -H 'If-None-Match: "0"'   # 304
```

## `POST /api/v1/donors/me/consents` (HU-05)
Body `{"purpose":"COMMUNICATIONS","granted":false}`: the wanted state of one consent, so repeating it changes nothing.
Answers `200` with the profile and its `ETag`. `COMMUNICATIONS` is opt-in: no donor has it until they grant it. A real
change increments the donor `version` (ADR-046); revoking also publishes `donors.consent.revoked` (donor id, purpose,
date) through the outbox in the same transaction, and granting publishes nothing. Revoked consents are kept as
evidence. Revoking `DATA_PROCESSING` answers `422 consent-not-revocable` (it means deleting the account); `400` for an
invalid body, `404` before the first `GET`.
```bash
curl -i -X POST http://localhost:8000/api/v1/donors/me/consents -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H 'Content-Type: application/json' -d '{"purpose":"COMMUNICATIONS","granted":true}'
```

## `GET /api/v1/donors/me/export` (HU-05)
Downloads what the service holds about the caller (role `donor`, profile found by the token's `sub`), the LOPDP right
of access. JSON with `exportedAt`, `account` (`email` and `name` from the token; ms-donors does not store them),
`profile` (blood type decrypted), `bloodTypeConfirmedAt`, `consents` (active and revoked), `profileChanges` (`field`,
`previousValue`, `changedBy` `SELF`/`STAFF`, `changedAt`; never which member of staff) and
`bloodTypeCorrectionRequests`. Sent with `Cache-Control: no-store` and `Content-Disposition: attachment`. `404` before
the first `GET /donors/me`; it creates nothing and publishes nothing.
```bash
curl -OJ http://localhost:8000/api/v1/donors/me/export -H "Authorization: Bearer $ACCESS_TOKEN"
```

## `DELETE /api/v1/donors/me` (HU-05)
Deletes the account by anonymization, immediately and for good. Role `donor`; a token with any staff role gets `403`.
The body repeats the email of the account (compared with the token's `email`, ignoring case and surrounding spaces):
`422 email-not-confirmed` if it is missing or different, or the token has none. `204` also when repeated; `409
concurrent-change` if the profile was being changed, and then nothing is deleted. The donor id and the donation history
stay; personal and health data, the link to the account and the audited values are removed, and each active consent is
revoked with its own `donors.consent.revoked`. `GET` and `PUT /donors/me`, consents and the correction request can
answer `409 concurrent-change` too: nothing was saved, repeat the request.

The service then deletes the Keycloak account of the token's `sub` (ADR-047); the client ends the session after the
`204`. Before changing anything it asks Keycloak: `403 account-not-deletable` for an account with a federation link, a
staff role, no `donor` or one Keycloak does not let the service manage; `503 identity-unavailable` if Keycloak cannot answer (through the API Gateway, its generic 503 body). If the deletion fails afterwards it is
audited and retried until Keycloak confirms, and meanwhile that account gets no new profile (410).
A client that gets a `503` repeats the `DELETE`, which is safe: the gateway can time out (its own 503) after the
deletion was already saved. Repeated 503s can open the gateway breaker of this service.

It needs the secret of the Keycloak client `ms-donors` in `DONORS_KEYCLOAK_CLIENT_SECRET` (the service does not start
without it) and reaches Keycloak at the realm of `KEYCLOAK_JWK_SET_URI`.
```bash
curl -i -X DELETE http://localhost:8000/api/v1/donors/me -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H 'Content-Type: application/json' -d '{"email":"ana@example.test"}'
```

## `PUT /api/v1/donors/{donorId}/blood-type` (recruitment)
Confirms or corrects the blood type (RN-10). The donor then reads `bloodTypeConfirmed: true` and cannot change it
(422 `blood-type-confirmed`). Audited with who did it and the previous value. Unknown donor → 404; if the profile
changes at the same time, 409 `blood-type-conflict` and nothing is saved: repeat the request (it is idempotent).

## Correction of a confirmed blood type (HU-04)
`POST /api/v1/donors/me/blood-type-correction` (donor, no body) → 202; 422 `blood-type-not-confirmed` if they can still
edit it. `GET /api/v1/donors/blood-type-corrections` (recruitment) lists the open ones (donor id and date); confirming
the donor's blood type closes the request.

## `PUT /api/v1/donors/me` (HU-03, HU-04)
Every changed field is audited in `profile_audit` with who, when and the previous value, encrypted at rest (RNF-03).
Replaces the editable profile of the caller: `birthDate`, `sex` (`FEMALE`/`MALE`), `weightKg`,
`preferredPointId`, the declared `bloodType` (`O+`, `AB-`…), `phone` (digits, optional `+`), `telegramUsername`
and `preferredChannel` (`TELEGRAM`/`EMAIL`/`PUSH`). A field left out or `null` is cleared. Nothing is
mandatory to save; `birthDate` and `sex` make the profile complete (`missingFields` says which are empty), and the save
that completes it publishes `donors.profile.completed` with the field names. `If-Match` carries the `ETag` read:
`428` (`if-match-required`) without it, `412` if the profile changed meanwhile, `400` for invalid values (names the fields only), `404` before
the first `GET`.
```bash
curl -i -X PUT http://localhost:8000/api/v1/donors/me -H "Authorization: Bearer $ACCESS_TOKEN" \
  -H 'If-Match: "0"' -H 'Content-Type: application/json' -d '{"birthDate":"1996-03-14","sex":"FEMALE"}'
```

## Contracts (RNF-10, V-02)
| Contract | File | Checked by |
|---|---|---|
| OpenAPI 3 (REST) | `docs/openapi/ms-donors.yaml` | `DonorsOpenApiContractIT` compares it with the served `/v3/api-docs`; Redocly lint in CI |
| AsyncAPI 3 (`yawar.events`: `donors.donor.registered`, `donors.profile.completed`, `donors.consent.revoked`) | `docs/asyncapi/ms-donors.yaml` | `DonorRegisteredSchemaContractIT`, `ProfileCompletedSchemaContractIT` and `ConsentRevokedSchemaContractIT` validate the real messages against their schemas; AsyncAPI CLI validate in CI |

```bash
make contract S=ms-donors                          # run the contract tests (Docker must be running)
make contract S=ms-donors CONTRACT_UPDATE=true     # after an intended API change: rewrite docs/openapi/ms-donors.yaml, then commit it
npx --yes @redocly/cli@2.83.0 lint docs/openapi/ms-donors.yaml --max-problems=0   # same lint as CI
npx --yes @asyncapi/cli@6.3.1 validate docs/asyncapi/ms-donors.yaml
```
On a mismatch the served spec is written to `ms-donors/target/openapi-actual.yaml`. The AsyncAPI file is edited by hand.
Swagger UI: `http://localhost:8081/swagger-ui/index.html` (disabled in Kubernetes).

## Layout (hexagonal)
```
src/main/java/ec/yawar/donors/
  domain/          aggregates, Donor, Consent, DonorRegistered, value objects — plain Java, checked by ArchitectureTest
  application/     use cases and ports
  infrastructure/  persistence, outbox, consumers, security (Keycloak realm roles → ROLE_*)
  interfaces/      REST controllers, OpenAPI definition
src/main/resources/db/migration/V1__init.sql   (outbox/inbox: yawar-platform V0_1)
```

## Runtime
- **Configuration:** from config-server (`CONFIG_SERVER_URL`, `yawar-config/ms-donors.yml`, profile `YAWAR_ENV`);
  required in Kubernetes (`CONFIG_IMPORT_MODE=""`, `CONFIG_FAIL_FAST=true`: a pod without configuration does not
  start) and optional locally.
- **Registry:** registers in Eureka with its IP (`prefer-ip-address: true`).
- **Security:** Keycloak JWT, issuer `KEYCLOAK_ISSUER_URI`, keys from `KEYCLOAK_JWK_SET_URI`, audience `yawar-api`;
  `/api/v1/donors/**` needs the `donor` role, everything else except probes and OpenAPI is denied.
- **Database:** HikariCP 10 connections, `statement_timeout` 5 s, `lock_timeout` 2 s; schema only through Flyway
  (`ddl-auto: validate`).
- **Probes:** `/health/live`, `/health/ready` (PostgreSQL; not RabbitMQ, the outbox keeps the events, ADR-048). **OpenAPI:** `/v3/api-docs`,
  Swagger UI at `/swagger-ui/index.html` (disabled in Kubernetes).
- **Observability:** OTLP traces and metrics to `OTEL_EXPORTER_OTLP_ENDPOINT` (Grafana otel-lgtm locally); logs are
  ECS JSON on stdout; `X-Correlation-Id` in every response.

## Build and run
```bash
make test S=ms-donors        # unit: value objects, role converter, ArchUnit hexagonal rules
make test-it S=ms-donors     # Testcontainers PostgreSQL 16 + RabbitMQ 4.2 (Docker must be running)
make coverage S=ms-donors    # all tests + 70 % gate, prints the JaCoCo report path
make up PROFILE=platform     # image built from the repo root (docker build -f ms-donors/Dockerfile .)
```
