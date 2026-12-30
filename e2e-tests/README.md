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

## Cold chain (YAW-243)
ms-cold-chain through the gateway with real tokens, MQTT readings and the events on RabbitMQ. Needs the compose profile
`coldchain` on top of `platform` (`make up PROFILE="platform coldchain"`; to start it next to a running stack without
recreating anything: `docker compose ... --profile coldchain up -d --no-deps timescaledb kafka mosquitto ms-cold-chain`).
The three classes are **skipped, with the reason, when the MQTT broker is not reachable or the cold-chain credentials are
not in the environment** (so the platform-only stack of the other tests, and the qa env file, stay green) and **fail** if `E2E_REQUIRE_COLDCHAIN=true` (set it wherever the cold chain must be there).

| Variable | Default | Meaning |
|---|---|---|
| `MQTT_URL` | `tcp://localhost:$MQTT_PORT` (1883) | Mosquitto |
| `MQTT_SENSOR_USER`, `MQTT_SENSOR_PASSWORD` | `sensor`, none (required) | the sensor account: it may only write `yawar/coldchain/+/temp` |
| `RABBITMQ_MGMT_URL`, `RABBITMQ_USER`, `RABBITMQ_PASSWORD` | `http://localhost:$RABBITMQ_UI_PORT`, `yawar`, none (required) | management API, to bind a temporary queue and read the events |
| `E2E_RABBITMQ_VHOST` | `yawar-dev` (`yawar-qa` for realm `yawar-qa`) | vhost of `yawar.events` |
| `MAILPIT_URL` | `http://localhost:$MAILPIT_UI_PORT` (8025); `none` switches the mail leg off | Mailpit API |
| `E2E_REQUIRE_COLDCHAIN`, `E2E_REQUIRE_ALERT_MAIL` | unset | `true` turns "cold chain / n8n not there" from a skip or a note into a failure |

`make e2e` exports all of them from `deploy/local/.env`. Every test takes its own logistics user (role `logistics`, created
through the admin API, deleted at the end) because the gateway limits each user to 60 requests a minute and the tests poll.

| Test | Flow |
|---|---|
| `e2e_coldchain_readingsOverMqtt_showUpInTheReadingsAndTheFridgeStatus_eachStoredOnce` | a logistics user registers a fridge (`201`, `Location`); it is `NO_DATA` and silent; five readings are published over MQTT and one of them twice more -> `GET readings` has exactly those five, oldest first, with the published timestamps and values; the fridge is `IN_RANGE` with the newest as last reading, listed under `IN_RANGE`; the summary counts add up; the count stays 5 for a settle period |
| `e2e_hu14_outOfRangeReadings_showAsExcursionWithin30s_alertOnce_thenRecoveryClosesIt` | readings out of range for 40 s of sensor time (the allowed time is 30 s) -> `EXCURSION` with `exceededAllowedTime` through the dashboard API within 30 s of the publish, listed under `EXCURSION`, open in the history; `started` and `detected` once each on RabbitMQ with the documented envelope and exactly the documented payload fields (no personal data); a reading back in range -> history `CLOSED` with the right start, end and duration, status `IN_RANGE`, `closed` once; the sensor repeats its last readings -> nothing new is published |
| `e2e_coldchain_withoutToken_everyEndpointReturns401`, `..._donorToken_...403`, `..._otherRoles_...403` | every cold-chain endpoint (list, register, summary, one fridge, readings, excursions): no token -> 401 with `WWW-Authenticate: Bearer`; a donor, a recruitment user and a user without roles -> 403 |
| `e2e_coldchain_donorCannotRegisterAFridge_noFridgeIsCreated`, `..._logisticsToken_getsThrough_andAnUnknownFridgeIsA404Problem` | the denied registration creates nothing; logistics gets 200 and an unknown id is a `fridge-not-found` problem (so the 403s are the roles, not a broken route) |

**Why the test is the sensor.** The readings are published by the test itself (Paho, the sensor account, the documented
topic and payload) and not by the `coldchain-simulator` container: the simulator draws from a seeded generator and stamps
readings with its own clock, so a test could not choose which reading is out of range at which instant, nor know how many
were sent. Here every timestamp and value is chosen, so the allowed time is crossed without waiting for it and the expected
start, end, duration and counts are exact. The simulator is exercised by the k6 ingestion test (`load-tests/`), where only
totals matter.

**What the alert assertion covers.** Always: the three events on RabbitMQ through a queue the test binds to `yawar.events`
(created through the management API, deleted at the end, expires by itself in 10 minutes if the test dies): `started`
(the alert), `detected` (the quarantine trigger) and `closed` (the resolved alert), each exactly once, envelope and payload
checked against `docs/asyncapi/ms-cold-chain.yaml`. When n8n consumes `n8n.coldchain-alerts` (compose profile `automation`,
mail to Mailpit): the mail `Yawar ALERT: <label> out of range` exactly once, and after the recovery `Yawar resolved: <label>
back in range` exactly once, also after the sensor repeats its readings; "exactly once" means the count stays at 1 for 10 s
after the mail arrived (a bounded window: a duplicate sent later than that is covered by the node tests of the workflow, not
here); the test removes those mails from Mailpit. Without
n8n the test prints a note and that leg is not asserted (the workflow's logic, dedupe and wording are covered by
`node --test deploy/n8n/*.test.mjs` and the manual check of `deploy/n8n/README.md`); `E2E_REQUIRE_ALERT_MAIL=true` makes its
absence a failure. Telegram is never exercised (no token in the tests).

Leftovers: fridges cannot be deleted through the API, so the fridges of a run (random labels, random location ids) and their
readings stay in `coldchain_db` until `make reset`; nothing in the tests depends on them.

## Inventory and the request saga (YAW-370)
ms-inventory and ms-distribution are optional compose profiles
(`make up PROFILE="platform inventory distribution"`). Their classes are **skipped, with the reason, while the routes
answer 503**, and **fail** with `E2E_REQUIRE_INVENTORY=true` (`InventoryAccessE2E`) and `E2E_REQUIRE_SAGA=true`
(`RequestSagaE2E`). The qa deployment sets both, because qa runs the two services.

| Test | Flow |
|---|---|
| `e2e_saga_requestThatCannotBeServed_isRejectedByInventoryWithInsufficientStock` | a logistics user registers a request for the hospital `quito-hcam` (50 units of `AB_NEG` platelets, `Idempotency-Key`) -> 202 `PENDING` with `Location`; ms-distribution asks ms-inventory over RabbitMQ and the request ends `REJECTED` with `INSUFFICIENT_STOCK` within 90 s, no unit attached, timeline `PENDING`, `REJECTED` |

**Why a request that cannot be served.** It is the smallest check that needs both services and the broker between them:
only ms-inventory answers `INSUFFICIENT_STOCK` (without its answer the request stays `PENDING` and ends in `SAGA_TIMEOUT`
after 5 minutes). It needs no stock and holds none: every unit is born `WHOLE_BLOOD` from a donation, so platelets are
never available. The whole saga with stock (reserve, dispatch, deliver, cancel, timeout) is covered by `saga-e2e-tests`,
which writes the units into the database and so cannot run against qa.

Leftovers: requests cannot be deleted through the API, so each run leaves one `REJECTED` request of `quito-hcam`.

## Traceability (YAW-383)
ms-traceability is an optional compose profile (`make up PROFILE="platform traceability"`). `TraceabilityLedgerE2E` is
**skipped, with the reason, while its route answers 503**, and **fails** with `E2E_REQUIRE_TRACEABILITY=true`, which the job
`records` sets.

| Test | Flow |
|---|---|
| `..._withoutToken_...401`, `..._donorRecruitmentAndNoRole_...403` | every endpoint (units, one unit, events, export, integrity) |
| `..._logistics_readsUnits_butNeitherTheLedgerNorTheDonors` | logistics reads the units without `donorId`; an unknown unit is a `unit-not-found` problem; the filter by donor, the events and the check of the chain are 403 |
| `..._aDonorRegisters_theEventIsInTheLedgerWithoutPersonalData_andTheChainIsWhole` | a donor registers -> `donors.donor.registered` reaches the ledger over RabbitMQ, without email nor Keycloak user; the hash chain is valid up to its position; the CSV of today has the same hash |

Leftovers: the ledger only grows, by design: the events of each run stay in `traceability_db`.

## Notifications (YAW-392)
ms-notifications is an optional compose profile (`make up PROFILE="platform notifications"`). `NotificationsInboxE2E` is
skipped or fails like the one above, with `E2E_REQUIRE_NOTIFICATIONS=true`. The mails end in Mailpit (`MAILPIT_URL=none`
leaves that check out) and there is no Telegram bot, so nobody is written to.

| Test | Flow |
|---|---|
| `..._withoutTokenIs401_andWithoutRoleIs403`, `..._eachRoleHasItsOwn` | the routes of the inbox, the settings, the deliveries and the contact requests |
| `..._aBooking_reachesTheOpenPageTheInboxAndTheMail` | a donor with the WebSocket open books a place -> the message and the new number arrive at the page, the inbox has it, one mail is sent and the log of deliveries has no address; reading it leaves the number at 0 |
| `..._anAdministratorAsksADonorToContactTheBloodBank_once` | the same `Idempotency-Key` twice -> one request and one message |

Leftovers: the messages and deliveries of the donors of the run stay in `notifications_db`, and their mails in Mailpit.

## Campaigns (YAW-412)
ms-campaigns is an optional compose profile (`make up PROFILE="platform notifications traceability campaigns"`).
`CampaignsLaunchE2E` is skipped or fails like the ones above, with `E2E_REQUIRE_CAMPAIGNS=true`. The invitation is a mail
in Mailpit (`MAILPIT_URL=none` leaves that check out): nobody is written to.

| Test | Flow |
|---|---|
| `..._withoutTokenIs401_andOnlyTheStaffOfCampaignsGetsIn` | no token 401; donor, logistics and no role 403; an auditor reads and cannot create; recruitment reads |
| `..._theLinkOfTheMailNeedsNoToken_andAnswersTheSameToAMadeUpCode` | `POST /api/v1/notifications/campaigns/unsubscribe` without a token and with a made-up code -> 204, `no-store` (skipped without ms-notifications) |
| `..._aLaunchInvitesTheDonor_andTheLedgerCannotJoinThemWithTheCampaign` | a donor accepts communications and the staff confirms AB- -> a campaign for AB- counts its audience, is launched and one mail reaches the donor; the results name nobody and an auditor reads a small number as masked; in the ledger the events of the campaign and those of the donor share no id and no `correlationId` (that part is skipped without ms-traceability, unless `E2E_REQUIRE_TRACEABILITY=true`) |

It needs the platform, ms-notifications, ms-traceability, ms-campaigns and MongoDB at once. The donor of the run opens
their notification settings before the launch: ms-notifications takes the verified address of a donor from their token,
and without it the invitation ends as not sent. The same rule of the ledger is proved without the stack by
`CampaignLedgerJoinIT` of ms-traceability.

Leftovers: the campaign is closed at the end (one may be open per blood type; a run that was killed leaves one, which the
next run ends first). The donor of the run was invited, so for 30 days no campaign invites them again.

## Analytics (YAW-423)
ms-analytics is an optional compose profile (`make up PROFILE="platform analytics"`). `AnalyticsForecastE2E` is skipped or
fails like the ones above, with `E2E_REQUIRE_ANALYTICS=true`. The training needs the fictitious demand: run
`make analytics-demo` once after the stack is up. Only the dataset `DEMO` is trained.

| Test | Flow |
|---|---|
| `..._withoutTokenIs401_andEachRoleGetsOnlyItsRoutes` | no token 401; donor and no role 403; recruitment reads the dashboard and not the expiry risk; logistics reads it; an auditor reads the forecast; only an administrator trains |
| `..._aTrainingOnTheFictitiousData_givesAForecast_andAReportThatSaysSo` | `POST /models/train` with DEMO -> 202 and the run; the same key is the same run; the run ends SUCCEEDED with a version -> 32 forecasts of the current model -> the report as CSV and as PDF |
| `..._aPeriodThatEndsBeforeItStartsIs400_andOneOverAYearToo` | a period that goes backwards, one of 400 days and a report without format -> 400 problem+json |

The class compiles and has not been run yet: it needs Keycloak, the platform, ClickHouse and ms-analytics at once.
The same rules are proved without the stack by the integration tests of the service.

Leftovers: each run adds a training run and, when it is better, a model version of the dataset `DEMO`.

## CI
Job `analytics` of `.github/workflows/ci.yml` tests ms-analytics on a stack of its own (ClickHouse does not fit next to
MongoDB and the services of `records`): the platform without ms-appointments, `make analytics-demo`,
`make e2e E2E_TESTS='Analytics*E2E'` and its k6 script in SHORT size. It is not part of the `ci` gate.

Job `records` of `.github/workflows/ci.yml` tests ms-traceability, ms-notifications and ms-campaigns on a stack of its own:
the platform and their compose profiles, `make e2e E2E_TESTS='Traceability*E2E,Notifications*E2E,Campaigns*E2E'` and their
k6 scripts in SHORT size. Like `e2e`, it is not part of the `ci` gate.

Job `e2e` of `.github/workflows/ci.yml` starts the compose profile `platform` (without Mailpit and Grafana) with a
`deploy/local/.env` of random secrets (`.github/scripts/e2e-env.sh`), imports the realm and runs `make e2e`.
config-server reads `deploy/local/e2e-config` instead of the private `yawar-uce/yawar-config` (needs a token); the
services keep their jar defaults, so the run does not depend on that repository. On failure the last 200 log lines of
every container are printed with the secrets of the `.env` replaced by `***`; the stack and its volumes are always
removed.
