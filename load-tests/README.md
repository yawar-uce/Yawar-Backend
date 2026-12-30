# load-tests

k6 load test of `GET /api/v1/donors/me` through the API Gateway to ms-donors (YAW-48, V-05, RNF-05).

## Run it
```bash
make up PROFILE=platform     # stack: Keycloak, API Gateway, ms-donors and shared infrastructure
make keycloak-import
make load                    # smoke; PROFILE=gate, load or stress for the longer ones
```
k6 runs from a pinned Docker image with the host network. Reports: `load-tests/results/summary.md` and
`summary.json` (git-ignored). A failed threshold ends with a non-zero exit code.

| Profile | Load | Passes when |
|---|---|---|
| `smoke` (CI) | 20 users, 1 min | p95 < 3 s, errors < 1 % |
| `gate` (blocks the qa promotion) | up to 50 users, about 7 min | p95 <= 2 s, errors < 1 % |
| `load` (V-05) | up to 100 users, about 7 min | p95 <= 2 s, errors < 1 % |
| `stress` | 100 to 300 users, about 16 min | p95 < 3 s, errors < 1 % |
| `rpm1k` (YAW-225) | 1,000 requests/min (about 17/s), 5 min, up to 40 users | p95 < 3 s, errors < 1 %, at most 5 % not sent |
| `rpm10k` (YAW-225) | 10,000 requests/min (about 167/s), 5 min, up to 300 users | p95 < 3 s, errors < 1 %, at most 5 % not sent |

`gate`, `load` and `stress` fix the number of users; `rpm1k` and `rpm10k` fix the throughput (k6
`constant-arrival-rate`): requests start at that rate whatever the latency, and the ones k6 could not start for lack of
a free user are `dropped_iterations`. They answer "does the infrastructure hold N requests per minute?".

The qa deployment ([deploy.yml](../.github/workflows/deploy.yml)) only runs `gate`, which blocks. `load`, `stress`,
`rpm1k` and `rpm10k` are manual and apart from the deployment: the workflow
[stress.yml](../.github/workflows/stress.yml) (Actions > stress > Run workflow, from the branch `qa`, choose the
profile) runs one against qa and keeps its report as the artifact `qa-stress-<profile>`; nothing requires it. It can
also be run with `make load PROFILE=rpm1k ENV_FILE=deploy/local/qa.env` (qa is the light single-node tier:
`rpm10k` shows its limit). 200 and 304 count as success; 429 and 5xx are errors. A failed token
refresh or a failed cleanup also fails the run.

## Users and safety
The gateway limits each user to 60 requests/minute and the test does not change that: every virtual user is its own
donor and waits 1.2 s between requests. Setup creates a temporary client `yawar-load` and the donors
(`load-donor-*@example.test`) through the Keycloak admin API; teardown deletes them, and the next run removes any
left by a killed run. The donor rows stay in `donors_db` (`make reset` removes them).

The script uses admin rights, so it only accepts the realms `yawar-dev` and `yawar-qa` and a Keycloak on
`localhost`/`127.0.0.1` (`LOAD_ALLOW_REMOTE_KEYCLOAK=true` allows another host, over HTTPS only).

## ms-appointments (YAW-239)
Four scripts drive ms-appointments through the gateway (`/api/v1/donation-points`, `/api/v1/appointments`). They share
`lib/yawar.js` (test data, tokens), `lib/mix.js` (the traffic) and `lib/report.js` (the report), and use their own client
`yawar-load-appts` and users `load-appt-*@example.test`, so they never delete what `donors-me.js` created.

```bash
make load-appointments                 # 100 donors, 1 min ramp + 5 min: list points, list slots, book + cancel
make load-appointments-stress          # 50, 100, 200, 300, 400 donors, 2 min each: where does it break?
make load-appointments-spike           # 20 donors, jump to 300 for 2 min, back to 20 for 2 min
make load-appointments-last-place      # 100 donors race for the one place of a slot
make load-appointments SHORT=true      # smoke size of every script; VUS=<n> and DURATION=<30s|5m> change the size
make load-appointments-clean           # remove what a killed run left (users, client, open load-point-* points)
```
**One appointments run at a time per realm.** The temporary client has a fixed id (`yawar-load-appts`) and the users a
fixed prefix, and `setup()` first deletes any client and user of that name, so a second run (or `make
load-appointments-clean`) started in the same realm while one is running would delete its client and users. There is
no per-run suffix on purpose: it would make a killed run's leftovers impossible to find. CI runs the scripts one after
the other.
`BASE_URL` (or `GATEWAY_URL`) is the gateway, `KEYCLOAK_URL`/`REALM` and the admin credentials come from
`deploy/local/.env` exactly as for `make load`. Reports: `load-tests/results/appointments-<name>.md` and `.json`.

| Script | Traffic | Passes when |
|---|---|---|
| `appointments-load.js` | per donor: 35 % list points, 30 % list the slots of the point, 35 % book + cancel; 1.2 s between requests | p95 <= 2 s (booking too), errors < 1 %, checks > 99 %. SHORT: 10 donors, 30 s, the same limits |
| `appointments-stress.js` | the same, in 5 stages up to `VUS` (default 400); every request tagged `stage=sN` | p95 < 2 s and errors < 1 % over the run. The report lists each stage and names the **breaking point**: the first stage with p95 >= 2 s or errors >= 1 %. A stress run that finds it ends with a failed threshold (exit code 99): that is the finding |
| `appointments-spike.js` | 20 donors, jump to `VUS` (300) in 10 s for 2 min, back to 20 for 2 min; requests tagged `phase` | baseline and recovery p95 < 2 s and errors < 1 %; spike p95 < 2 s and errors < 5 % |
| `appointments-last-place.js` | `VUS` (100) donors, one request each, released at the same instant, for the only place of a slot | exactly 1 x 201 and no double booking; every other answer is either 409 slot-full or the 503 of the gateway's bulkhead with `Retry-After` (counted and reported separately, together `VUS` - 1); zero other statuses and zero other 5xx; every request sent; afterwards the slot is no longer offered. Exact counts: one double booking fails the run. `RACE_URL=http://localhost:8082` sends only the race straight to the service (the report then says so instead of "the gateway"), where only 201 and 409 are possible (see the bulkhead of the gateway below) |

**The 2 s limit.** The gateway cuts every call at 2 s (RNF-05, time limiter) and answers 503, which these scripts count as
an error. So latency above 2 s is enforced as errors (stress and spike: the error limits), and the p95 limit of 2 s
only has to hold for the answers that do arrive; there is no p95 limit above the gateway's cut.

**Setup cost.** The gateway limits a user to 60 requests/minute, so every virtual user is its own donor (as in
`donors-me.js`). `setup()` creates the client, one staff user (role `recruitment`, creates the donation points) and the
donors through the Keycloak admin API, registers each donor in ms-donors (first `GET /donors/me`) and waits until its
eligibility has reached ms-appointments over RabbitMQ, proven by booking and cancelling a place of a probe slot. That takes
about 0.3 s of Keycloak work per donor: 10 to 20 s for the SHORT sizes, 40 s for 100 donors, 2 to 3 minutes for 300 to
400. `teardown()` closes the points and deletes the client and the users (also after failed thresholds). A killed run
leaves them: the next run's `setup()` deletes the client and the users (page by page until none remain) but **not** the
points, which stay ACTIVE and listed; `make load-appointments-clean` removes all of it. The donor rows stay in `donors_db` and the closed points and cancelled appointments in
`appointments_db` (`make reset` removes them). 429 counts as an error, like 5xx; 409 and 503 are expected only where
the script says so (the race expects 409 slot-full or the bulkhead's 503, nothing else).

The gateway's circuit breaker of `ms-appointments` opens on 50 % of 502/503/504 or timeouts (2 s) in 20 calls, so a
stress run that overloads the service shows first as slow answers, then as 503 from the breaker for 30 s.

**Bulkhead of the gateway.** Every route of the gateway has a semaphore bulkhead, **per route and per gateway
replica**: 50 concurrent calls for ms-donors and for ms-appointments (the sizing is in
[api-gateway/README.md](../api-gateway/README.md)). A call that does not fit is answered at once with 503 and
`Retry-After: 1`; it is not a failure of the service and never opens the circuit. Before YAW-33 the limit was the
library default of 25 and the rejections opened the breaker, so 100 donors firing at the same instant got 25 answers
and then 503 for 30 s (`Retry-After: 30`); `appointments-last-place.js` with 100 donors found it.

Because the limit is 50 and not unlimited, a race of 100 donors through the gateway may legitimately see some 503 with
`Retry-After: 1` instead of 409: whichever requests find the bulkhead full. The test contract is therefore not "99 x
409" but: exactly one 201, no double booking, every other answer 409 slot-full **or** that bulkhead 503 (counted and
reported separately), no other status and no other 5xx (an open circuit's 503 has `Retry-After: 30` and fails the run),
and the slot is no longer offered afterwards. A donor that got the 503 would retry after `Retry-After` and then get
409. How many requests are shed depends on how many are in flight at the same instant, so the report shows the count
instead of asserting it; the exact count (10 admitted, 50 rejected, the counter `yawar.gateway.bulkhead.rejected`
equal to 50) is asserted by `BulkheadFullIT` in the gateway.

Verified manually on 2026-12-11 (CI does not run this): gateway rebuilt from this branch, `make e2e` 13 tests passed,
`make load-appointments-last-place SHORT=true` (20 donors) gave 1 x 201, 19 x 409, 0 x 503 from the bulkhead and no other
answer, p95 36 ms. The 100-donor race through the gateway was **not** run live (only the 20-donor size), so the share
of 503 at that size is not measured; `make load-appointments-clean` was run against a realm with nothing left over
(0 users, 0 clients, 0 points), not against a killed run.

**Clean-up after a killed run.** `make load-appointments-clean` (script `appointments-clean.js`, one iteration, no load):
deletes the temporary client and every `load-appt-*@example.test` user in pages of 100 until none remain, creates its
own temporary client and staff user (role recruitment), closes every ACTIVE point named `load-point-*` (all pages of
`GET /donation-points`) with that user and deletes the staff user and the client again. It only touches those two
prefixes. Against qa: `make load-appointments-clean ENV_FILE=deploy/local/qa.env` (with
`LOAD_ALLOW_REMOTE_KEYCLOAK=true` if the qa Keycloak is not on localhost, over HTTPS; the admin guard of the other
scripts applies). Never while another appointments run uses the realm. The closed points and their cancelled
appointments stay in `appointments_db`.

## ms-cold-chain (YAW-242)
Five scripts drive ms-cold-chain through the gateway (`/api/v1/fridges`, role `logistics`). They share `lib/coldchain.js`
(test data, tokens, the traffic) and `lib/report.js`, and use their own client `yawar-load-cc` and users
`load-cc-*@example.test`, so they never delete what the other families created. Needs the stack **and** the compose
profile `coldchain` (`make up PROFILE="platform coldchain coldchain-simulator"`, or start only `timescaledb kafka mosquitto
ms-cold-chain` next to a running stack with `docker compose ... --profile coldchain up -d --no-deps ...`).

```bash
make load-coldchain                  # 100 users read the dashboard for 5 min while the simulator ingests in the background
make load-coldchain-stress           # 50, 100, 200, 300, 400 users, 2 min each: where does it break?
make load-coldchain-spike            # 20 users, jump to 300 for 2 min, back to 20 for 2 min
make load-coldchain-ingest           # 50 fridges x 2, 5, 10, 20 readings/s, 1 min each, then: was every reading stored once?
make load-coldchain SHORT=true       # smoke size of every script (10 to 40 users, under 2 minutes each); VUS, DURATION, FLEET
make load-coldchain-clean            # remove what a killed run left (users, client, simulator containers)
```
Reports: `load-tests/results/coldchain-<load|stress|spike|ingest>.md` and `.json`, plus the simulator logs and
`coldchain-<name>-stages.json` (what was published, when). The scripts are started by `load-tests/coldchain.sh`; `make` only
passes the variables. One cold-chain run at a time per realm (fixed client id and user prefix, as for appointments).

| Script | Traffic | Passes when |
|---|---|---|
| `coldchain-load.js` | per user: 25 % list of fridges (a fifth of them `status=EXCURSION`), 15 % summary, 25 % one fridge, 25 % its readings of the last hour, 10 % its excursions; 1.2 s between requests | p95 <= 2 s (readings too), errors < 1 %, shed < 5 %, no other 503, checks > 99 %. SHORT: 10 users, 30 s, the same limits |
| `coldchain-stress.js` | the same, in 5 stages up to `VUS` (default 400); requests tagged `stage=sN` | p95 < **1.5 s** (below the gateway's 2 s cut), errors < 1 %, shed < 5 % over the run. The report names the **breaking point**: the first stage that crossed one of them. A stress run that finds it ends with a failed threshold (exit code 99): that is the finding |
| `coldchain-spike.js` | 20 users, jump to `VUS` (300) in 10 s for 2 min, back to 20 for 2 min; tagged `phase` | baseline and recovery p95 < 2 s, errors < 1 %, shed < 1 %; spike p95 < 2 s and errors < 5 % (shed reported, not gated) |
| `coldchain-ingest.js` + `coldchain.sh ingest` | the simulator publishes for 50 fridges at 2, 5, 10, 20 readings/s each (100, 250, 500, 1000 readings/s), 60 s per stage (`FLEET`, `RATES`, `STAGE_SECONDS`) | every reading the broker acknowledged is stored exactly once, per stage, up to `INGEST_GATE` (default 250 readings/s, 25 times the design load of 10/s); above it a loss is the reported **breaking point** and does not fail the run; more stored than published always fails. Per gated stage the simulator's own failed publishes are limited too: `failed_rate <= 0.005` (0.5 % of what it tried). If the stored count after the run could not be taken, the report says **FAILED**, never "OK". SHORT: 10 fridges at 2 and 5 readings/s (20 and 50 readings/s), 20 s per stage |
| `coldchain-clean.js` | one iteration, no load | n/a |

**Shed is not an error.** The gateway has a bulkhead per route (200 concurrent calls for routes without their own limit,
which includes ms-cold-chain); a call that does not fit gets a 503 problem+json with `Retry-After` 1. The scripts count it
in `coldchain_shed` and keep it out of `coldchain_errors`, which the thresholds gate on; `http_req_failed` is not used
because it would count the shed answers as failures. The p95 is read from answers with status 200 only, so quick 503s cannot
flatter it. Any other non-200 (401, 403, 429, 500, a breaker 503 with `Retry-After` 30) is an error, and a 503 that is not
the bulkhead's is counted apart and must stay at zero.

**Users and the per-user limit (60 requests a minute).** Every virtual user is its own logistics user (role `logistics`,
created and deleted through the Keycloak admin API, think time 1.2 s, about 50 requests a minute); the ingestion check reads
the fleet with one user per 5 fridges. Same admin guard as the other scripts (realms `yawar-dev` and `yawar-qa`, a local
Keycloak unless `LOAD_ALLOW_REMOTE_KEYCLOAK=true` over HTTPS).

**The fleet.** `FLEET` fridges (default 50, SHORT 10) with the fixed labels `load-cc-fridge-001...` in one fixed location,
registered with a fixed `Idempotency-Key` per label: a repeat returns the stored fridge, so every run finds the same fleet in
any database and nothing grows with the runs. Fridges cannot be deleted through the API, so these 50 stay in `coldchain_db`
(`make reset` removes them locally); `make load-coldchain-clean` removes only the Keycloak objects and simulator containers.

**Ingestion: the simulator container, not an xk6 extension.** k6 core has no MQTT. The test drives the
`coldchain-simulator` container (the one CI and the cluster build) in stages and then counts through the API. Why that and
not an xk6 MQTT extension: (1) the simulator's count of published readings is exact, every reading it counts was acknowledged
by the broker at QoS 1 and carries a unique timestamp (a tick of a virtual clock), so "stored = published" is an equality
that fails on a gap and on an excess; (2) it is the same artefact the cluster runs, with the real MQTT 5 client and the sensor
account; (3) an xk6 build needs Go, a compile and an extension module on every run, which would have to be pinned and rebuilt
in CI for no gain. k6 stays the tool for what it does well: the HTTP load and the exact count. The stages run one after the
other (`docker compose run`, one-off container, removed at the end); the dashboard scripts start one simulator in the
background for the length of the script (2 readings/s for each fridge of the fleet), so they read while the pipeline writes,
and verify the same integrity afterwards.
The count: `GET /api/v1/fridges/{id}/readings?from&to&size=1` returns `total` for the window of the stage (the windows are
the instants around the simulator run, its readings carry timestamps inside it), summed over the fleet; the script waits up
to `DRAIN_S` (120 s) for the backlog and gives up earlier when nothing new arrives for 30 s (what is missing is lost, not
late). The SQL equivalent, run by hand against the database (the primary key is `(sensor_id, ts)`, so the two numbers can
differ only if the key were broken):
```bash
docker compose --env-file deploy/local/.env -f deploy/local/compose.yaml --profile coldchain exec -T timescaledb \
  psql -U postgres -d coldchain_db -At -c "SELECT count(*), count(DISTINCT (r.sensor_id, r.ts)) FROM reading r JOIN fridge f ON f.id = r.sensor_id WHERE f.label LIKE 'load-cc-fridge-%' AND r.ts >= '<from>' AND r.ts < '<to>'"
```
**The sustained rate.** The report does not divide the readings stored in the window of a stage by the length of that
window: the readings are counted by the time the sensor measured them, so that is the rate the simulator published at,
whatever the pipeline did (a backlog that drains later still lands in the window). What the report gives is measured on
the wall clock: after the last stage the script samples the stored count every 10 s, and when the pipeline was behind, the
growth between the first and the last sample that still grew is the rate at which it drains, its sustained rate. When
nothing is left to drain, the report says so: the pipeline kept up and the sustained rate is at least the acknowledged
rate of the last stage, and nothing more is known. To find the ceiling, run one stage per run (`RATES=10`) and a stage
longer than the broker's buffer divided by the excess (`20000 / (rate - sustained)` seconds), with `DRAIN_S` large.

**Where it loses readings, and how to know.** The ingestor takes one reading at a time from Mosquitto, publishes it to
Kafka and waits for the ack (ADR-049). The readings that it has not taken wait in the broker's queue for its session, at
most 20000 (`max_queued_messages`). While the rate stays below what the ingestor can take, the queue does not grow and a
stage can last any time. Above it the queue grows by the excess per second and, when it is full, the broker drops new
messages: readings that the sensor was already told were delivered (QoS 1 acknowledges the broker, not the database). It
is detected by the gauge `coldchain.ingest.lag.seconds` (the age of the last reading that was read: it climbs before
anything is lost) and by the line `Outgoing messages are being dropped for client` in the log of Mosquitto, which is an
alert on its own; the integrity check of this script finds the loss afterwards.

**Against qa.** The dashboard scripts run against any gateway: `make load-coldchain INGEST=false BASE_URL=https://<host>
KEYCLOAK_URL=https://<host>/auth ENV_FILE=deploy/local/qa.env LOAD_ALLOW_REMOTE_KEYCLOAK=true` (plus `REALM=yawar-qa`), and
`make load-coldchain-clean` with the same variables afterwards if a run was killed. The ingestion test cannot: Mosquitto is
reachable only inside the cluster, so it needs the compose stack here (or a `kubectl port-forward` plus a simulator pointed at
it, which was not tried). Nothing here was run against qa.

**What was verified manually (2026-12-11, local compose, `ms-cold-chain` 768 MB, one replica; CI does not run the full sizes).**
- SHORT of the four scripts and of the ingestion test: all thresholds passed (the integrity check, 10 fridges at 2 and 5
  readings/s each, that is 20 and 50 readings/s, 20 s per stage, published 1 420 readings in two stages and stored 1 420).
- `make load-coldchain` full size (100 users, 1 min ramp + 5 min; before the other changes of that day, the p95 limit of 1.5 s
  would have passed too): 27 723 requests (72.1/s), p95 22 ms, p99 54 ms, max 412 ms,
  errors 0.00 %, shed 0 (0 of 27 723), no other 503, checks 27 723 of 27 723; the simulator published 44 049 readings in the
  background (100/s, 1 not published because the broker did not acknowledge it) and all 44 049 were stored exactly once (API
  and the SQL above agree).
- `make load-coldchain-ingest` before the change of `linger.ms` (60 s stages, one run of four stages): 100 readings/s: 6 050
  published, 6 050 stored; 250/s: 15 003 and 15 003; **500/s: 29 804 published, 25 253 stored; 1 000/s: 59 592 published,
  10 347 stored**, with `Outgoing messages are being dropped for client ms-cold-chain-ingestor` in the log of Mosquitto. The
  earlier version of this section called 409 readings/s the breaking point; that number was the stored count divided by the
  window, which is not a rate of the pipeline (see "The sustained rate"), and the cause it gave was a guess. The cause: the
  Kafka producer waited `linger.ms` (5 ms by default in kafka-clients 4) for every reading, one reading at a time, so one
  replica took about 170 readings/s and a queue of 20000 filled in well under a minute at 500/s (ADR-049).
- After `linger.ms: 0` (180 s per stage, one stage per run, 50 fridges, one replica, 768 MB, 2026-12-11):

  | Nominal readings/s | Published (acknowledged by the broker) | Stored | Failed publishes (not acknowledged) | Left to drain after the stage |
  |---|---|---|---|---|
  | 100 | 18 049 | 18 049 | 1 | none |
  | 250 | 44 919 | 44 919 | 131 | none |
  | 500 | 89 161 | 89 161 | 889 | none |

  The per-stage gate `failed_rate <= 0.005` is close to what was measured: 131 failed publishes of 45 050 tried at 250/s are
  0.29 %, and the 500/s stage (889 of 90 050, 1.0 %) is above it, which is why it is not gated. Those failures are the
  simulator's MQTT window (a reading it could not hand to the broker, so it is not published and not lost), not readings of
  the pipeline, but a slower machine can cross 0.5 % at 250/s and fail the run with nothing lost.

  Nothing was lost at any of them, and the pipeline never had a backlog (the count was complete when the last stage ended), so
  the sustained rate of one replica is at least about 490 readings/s and its ceiling was **not** reached: at 500/s the
  simulator itself failed 1.0 % of its publishes (its MQTT window), so a higher rate would need a better load generator.
  No line `Outgoing messages are being dropped` was logged. `INGEST_GATE` stays at 250 readings/s (25 times the design load
  of 10/s, an assumption: the documents give no number), at or below the measured rate; the stage at 500/s is above it only by
  convention. The run with `linger.ms` 5 was not repeated, so the improvement is the one between the numbers above and the
  60 s run before, not a controlled A/B.
- Not run: full-size stress and spike (memory; the SHORT sizes passed), anything against qa, and the ingestion with more than
  one ms-cold-chain replica (the design allows one).
- `make load-coldchain-clean` after a run whose k6 container was killed during setup removed 1 client and 10 users, and
  removed nothing on the second call.

## ms-traceability (YAW-383)
`make load-traceability` (compose profile `traceability`): 50 auditors read pages of events (45 %), pages of units (35 %),
the chain of a unit (15 %) and check the hash chain (5 %); it writes nothing. It passes when p95 < 1.5 s, errors < 1 %, shed
by the bulkhead < 5 % and no check finds the chain broken. `SHORT=true`: 10 auditors, 30 s, the same limits. It uses the
temporary client and users of the cold-chain scripts: one at a time per realm, and `make load-coldchain-clean` after a killed
run. Report: `load-tests/results/traceability-load.md` and `.json`.

## ms-notifications (YAW-392)
`make load-notifications` (compose profile `notifications`): 50 logistics users read the number of the bell (50 %), the inbox
(35 %) and the unread messages (10 %) and mark all as read (5 %). It creates no event, so nobody is written to. Limits,
`SHORT=true`, users and clean-up as `load-traceability`. Report: `load-tests/results/notifications-load.md` and `.json`.

## ms-campaigns (YAW-412)
`make load-campaigns` (compose profile `campaigns`): 50 recruitment users read the list of campaigns (50 %), the active
ones (25 %) and the templates (25 %). It creates and launches no campaign, so no invitation goes out. Limits,
`SHORT=true`, users and clean-up as `load-traceability`. Report: `load-tests/results/campaigns-load.md` and `.json`.
Written and checked with `k6 inspect`; not run yet against a stack.

## ms-analytics (YAW-423)
`make load-analytics` (compose profile `analytics`): 100 logistics users read the dashboard of the last 30 days (50 %), the
expiry risk (20 %), the forecast of the fictitious data (20 %) and the report of the last week as CSV (10 %). It trains
nothing and writes nothing. p95 under 2 s; the other limits, `SHORT=true`, users and clean-up as `load-traceability`.
Report: `load-tests/results/analytics-load.md` and `.json`. Written and checked with `k6 inspect`; not run yet against a
stack. The same load is measured without the gateway on every build by `IndicatorsLoadIT` of the service.

## CI
Job `load` of `.github/workflows/ci.yml` starts the same stack as `e2e` with random secrets, runs `make load`, adds
the table to the job summary, publishes the check "load (k6) results" (a JUnit test case per threshold) and uploads the artifact `load-test-reports`. It is not part of the `ci` gate. It then runs
the four ms-appointments scripts in SHORT size (`make load-appointments* SHORT=true`, about 4 minutes) and adds their
reports to the same summary and artifact.

The cold-chain scripts run in their own job `coldchain` (also outside the `ci` gate), together with the cold-chain e2e tests:
the platform without ms-appointments, the profile `coldchain`, Mailpit and n8n, then `make load-coldchain-ingest`,
`load-coldchain`, `load-coldchain-spike` and `load-coldchain-stress` with `SHORT=true` (all four run even if one fails), and
their reports go to the job summary and the artifact `coldchain-load-test-reports`. Estimate, not measured on a runner: 20 to
30 minutes (image builds 5 to 8 with a cold cache, e2e 3, k6 about 8). The 14 containers used about 4 GB when measured locally.

`make load-traceability SHORT=true`, `make load-notifications SHORT=true` and `make load-campaigns SHORT=true` run in the
job `records`, after the end-to-end tests of the three services and on the same stack; their reports are in the summary of the job and in the artifact `records-load-test-reports`.

`make load-analytics SHORT=true` runs in the job `analytics`, after its end-to-end tests and on its stack (the platform
without ms-appointments, ClickHouse and ms-analytics); report in the summary and in the artifact
`analytics-load-test-reports`.
