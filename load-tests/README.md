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

## CI
Job `load` of `.github/workflows/ci.yml` starts the same stack as `e2e` with random secrets, runs `make load`, adds
the table to the job summary, publishes the check "load (k6) results" (a JUnit test case per threshold) and uploads the artifact `load-test-reports`. It is not part of the `ci` gate. It then runs
the four ms-appointments scripts in SHORT size (`make load-appointments* SHORT=true`, about 4 minutes) and adds their
reports to the same summary and artifact.
