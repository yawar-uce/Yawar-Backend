# e2e-tests

API-level end-to-end tests (YAW-47): REST Assured + JUnit 5 + AssertJ against the **running stack**
(Keycloak -> API Gateway -> ms-donors -> PostgreSQL). There is no web app yet, so the flows are driven through the
gateway's REST API; when the web app exists, Playwright covers the browser flows and these tests stay as the fast
API smoke.

The module is **standalone** (own `pom.xml` and Maven wrapper) and is not in the root aggregator's default modules,
so `./mvnw verify` at the root never needs the stack. The root pom lists it under the `e2e` profile only.

## Run it locally
```bash
make up PROFILE=platform     # config-server, Eureka, API Gateway, ms-donors + shared infrastructure
make keycloak-import         # realm yawar-dev (not needed if the stack just started: keycloak-config already applied it)
make e2e                     # = ./mvnw -B -f e2e-tests/pom.xml verify with the variables of deploy/local/.env
```
Reports: `e2e-tests/target/failsafe-reports/` (JUnit XML). Tests are `*E2E.java` and run in failsafe's
`integration-test` phase; `-DskipTests` only compiles them.

| Variable | Default | Meaning |
|---|---|---|
| `GATEWAY_URL` | `http://localhost:8000` (`GATEWAY_PORT`) | API Gateway |
| `KEYCLOAK_URL` | `http://localhost:8080` (`KEYCLOAK_PORT`) | Keycloak; must be the host the services expect as token issuer (`KEYCLOAK_ISSUER_URI`) |
| `REALM` | `yawar-dev` | realm of the tokens |
| `KEYCLOAK_ADMIN_USER`, `KEYCLOAK_ADMIN_PASSWORD` | none (required; in `deploy/local/.env`) | master-realm admin, only used to create and delete the test client and users |

## What the tests do
Once per run (`E2eEnvironment`): through the Keycloak admin API it creates the confidential client `yawar-e2e` and three
users (random passwords, `@example.test`): a **donor** (verified email, `privacy_consent=accepted`, default roles
so role `donor`), a **no-donor** (all realm roles removed) and a throwaway donor used to wait until the gateway
reaches ms-donors (up to 150 s: the gateway answers 401 even before ms-donors is registered in Eureka, so only a
real call proves readiness). Tokens come from the password grant on `yawar-e2e`. At the end the client and the
users are deleted (a crashed run leaves nothing that blocks the next one: a stale client is removed first).

**Why a test-only client:** `yawar-web` is a public Authorization Code + PKCE client with no direct access
grants, and it must stay that way (a password grant on it would be a hole in production). A browser login cannot be
scripted without a browser, so `yawar-e2e` exists only while the tests run, is not in the realm file, and gets the
protocol mappers and default scopes **copied from `yawar-web` at run time** (API audience `yawar-api`, `privacy_consent`,
`idp`), so its tokens have exactly the claims of a real login.

| Test | Flow |
|---|---|
| `e2e_hu01_donorFirstCall_createsProfileThroughGateway` | `GET /api/v1/donors/me` -> 200, ETag, `consents[0].purpose = DATA_PROCESSING`, `X-Correlation-Id` |
| `e2e_hu01_secondCallWithIfNoneMatch_returns304` | same ETag back -> 304, same donor id |
| `e2e_gateway_withoutToken_returns401ProblemJson` | 401, `application/problem+json`, `WWW-Authenticate: Bearer` |
| `e2e_gateway_userWithoutDonorRole_returns403` | valid token without role `donor` -> 403 |
| `e2e_gateway_corsPreflightFromMobileOrigin_allowed` | `OPTIONS` with `Origin: capacitor://localhost` -> 200 and the origin echoed |
| `e2e_gateway_corsPreflightFromUnknownOrigin_rejected` | other origin -> 403, no `Access-Control-Allow-Origin` |
| `e2e_gateway_unknownRoute_isDenied` | `/api/v1/does-not-exist` -> 401 without token, 403 with a donor token. `/fallback/**` -> 403 from the gateway; behind an Ingress (`KEYCLOAK_URL` below `GATEWAY_URL`, as in qa) it is the web app that answers (200 HTML), because only `/api`, `/ws` and `/auth` leave the web |

ms-appointments and the eligibility chain (YAW-239, YAW-240, YAW-43), through the gateway with real tokens. A fourth
user, the staff account, is created per run with the realm role `recruitment` (`KeycloakAdmin.assignRealmRole`) and
deleted with the others; every test donor is its own Keycloak user. Each class creates its own donation point
(random name) and closes it at the end, so a run leaves no open point and needs nothing from the stack's data.

| Test | Flow |
|---|---|
| `e2e_hu03_sc1_moreDonorsThanPlaces_exactlyCapacityBook_restGetSlotFull` | 7 donors, registered in ms-donors and made bookable (book + cancel of a probe place), book at the same instant a slot of capacity 3 -> exactly 3 x 201 and 4 x `409 slot-full`, no 5xx; the slot is no longer offered; each winner holds that slot |
| `e2e_hu03_sc1_repeatedPostWithTheSameIdempotencyKey_returnsTheSameAppointment` | same key and slot three more times -> 201, same appointment and `Location`, one BOOKED appointment; same key with another slot -> `422 idempotency-key-reused` |
| `e2e_hu03_sc2_completeProfile_bookToday_recordDonation_thenNotEligibleUntilTheInterval` (`MALE`, `FEMALE`) | register + complete the profile -> `409 donor-not-ready` + `Retry-After: 5` until `donors.eligibility.changed` is projected -> book a slot of today -> staff record the donation (201, replay with the same key = same donation) -> intake list shows COMPLETED -> booking again ends in `422 not-eligible` with `nextEligibleDate` = donation day + 3 months (male) / 4 months (female), the documented defaults of ms-donors -> the donor's export in ms-donors shows `lastDonationDate` and `nextEligibleDate` |
| `e2e_hu03_sc3_incompleteProfile_intakeIsRefusedWithProfileIncomplete` | registered donor without birth date and sex books today; recording -> `422 profile-incomplete`, the appointment stays BOOKED |
| `e2e_hu03_intakeEndpoints_withADonorToken_return403` | donor token on `POST /appointments/{id}/donation` and `GET /appointments?pointId=..` -> 403 |

**A slot for today.** The API only offers slots after "now" and generates them from the weekly schedule when a point is
created, so the intake tests give the point a window 00:00-23:55 in 5-minute slots for today's weekday and book the first
slot at least 4 minutes ahead (intake only needs the appointment to be dated today, not the slot to have started).
No slot of today can be produced from 23:50 on (Ecuador time). Each test that books today (not only the class) checks,
before it starts, that the local day still has its time budget (4 minutes ahead + two waits of up to 90 s for the
projection + 2 minutes of margin = 9 minutes, so about 23:51) and is skipped by an assumption otherwise; nothing is
written to the database to get around it. The booking test uses slots six days ahead and runs at any hour. The tests
poll the donor's readiness every 3 s (the `Retry-After` is 5 s and the per-user limit is 60 requests per minute).

The interval between donations is not read from the environment of the test JVM: the expectation defaults to the
documented P3M (male) and P4M (female) and can be changed with `-De2e.donors.min-interval.male=P3M` and
`-De2e.donors.min-interval.female=P4M` if the stack runs with other `DONORS_MIN_INTERVAL_*` values.

Not covered yet: the `DonorRegistered` event on RabbitMQ (`yawar.events` has no queue bound to it until a consumer
exists; the outbox row is already checked by `Hu01Sc1AcceptanceIT` in ms-donors).

Safety guard (`E2eConfig`, unit-tested without a stack): only the realms `yawar-dev` and `yawar-qa` are accepted, and
`KEYCLOAK_URL` must be `localhost`/`127.0.0.1` unless `E2E_ALLOW_REMOTE_KEYCLOAK=true` (the tests use admin rights).

Local runs leave data behind: the Keycloak client and users are deleted, but the donor rows the first `GET /donors/me`
created stay in `donors_db` (and their outbox rows). They belong to random users that no longer exist,
and `make reset` removes them together with every other local volume.

## CI
Job `e2e` of `.github/workflows/ci.yml` starts the compose profile `platform` (without Mailpit and Grafana) with a
`deploy/local/.env` of random secrets (`.github/scripts/e2e-env.sh`), imports the realm and runs `make e2e`.
config-server reads `deploy/local/e2e-config` instead of the private `yawar-uce/yawar-config` (needs a token); the
services keep their jar defaults, so the run does not depend on that repository. On failure the last 200 log lines of
every container are printed with the secrets of the `.env` replaced by `***`; the stack and its volumes are always
removed.
