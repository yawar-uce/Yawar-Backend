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

## CI
Job `load` of `.github/workflows/ci.yml` starts the same stack as `e2e` with random secrets, runs `make load`, adds
the table to the job summary, publishes the check "load (k6) results" (a JUnit test case per threshold) and uploads the artifact `load-test-reports`. It is not part of the `ci` gate.
