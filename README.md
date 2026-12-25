# Yawar — Backend

Monorepo of the Yawar blood-donation platform (Ecuador). Java 21 / Spring Boot, hexagonal architecture.

## Layout
```
pom.xml, mvnw, .mvn/         root aggregator (packaging pom) that only lists the modules
yawar-platform/              shared library: event envelope, outbox, inbox, correlation id
config-server/ discovery-service/ api-gateway/   platform services (Sprint 2)
ms-donors/ ms-appointments/ …   one top-level folder per microservice, named exactly as in Jira
e2e-tests/                  API-level end-to-end tests (REST Assured), standalone, root profile `e2e`
saga-e2e-tests/             the dispatch saga with the real ms-inventory and ms-distribution (Testcontainers)
shortage-e2e-tests/         a shortage forecast with the real ms-analytics and ms-campaigns (Testcontainers)
deploy/local/                docker compose for the local environment (.env.example, init scripts)
deploy/kind/                 local Kubernetes cluster (kind)
deploy/helm/                 Helm: umbrella chart yawar (qa, production) + shared chart yawar-service
deploy/keycloak/             Keycloak realm configuration as code, per environment
deploy/ad/                   Samba AD (staff directory, domain yawar.lab)
infra/terraform/             AWS: module yawar-k8s, environments qa and production, tests
docs/                        branching, ADRs (docs/adr), QA plans and reports (docs/qa)
.github/                     workflows, rulesets, PR template
Makefile                     single entry point (`make help`)
```

## Services
| Service | What it does | Jira | Deployed in |
|---|---|---|---|
| Identity (Keycloak + [`api-gateway`](api-gateway/README.md)) | Login, roles, AD federation; JWT validation, RBAC, rate limit, CORS | EP-07 | qa and production |
| [`ms-donors`](ms-donors/README.md) | Donor registration, profile, consents and eligibility | EP-01 | qa and production |
| `ms-appointments` | Donation points, slots, bookings and intake | EP-02 | qa and production |
| `ms-cold-chain` and [`coldchain-simulator`](coldchain-simulator/README.md) | Sensor readings, temperature excursions and the cold-chain dashboard | EP-03 | qa and production (the simulator only in qa) |
| [`ms-distribution`](ms-distribution/README.md) | Blood requests of the hospitals and the dispatch saga with [`ms-inventory`](ms-inventory/README.md) | YAW-297 | not deployed yet |
| [`ms-traceability`](ms-traceability/README.md) | Append-only ledger of the domain events with a hash chain, and the chain of each blood unit | YAW-379 | not deployed yet |
| [`ms-notifications`](ms-notifications/README.md) | Messages to the donors by Telegram or email, and the inbox of donors and staff | YAW-386 | not deployed yet |

`config-server` and `discovery-service` are platform services and are deployed with the gateway. In both environments ms-donors,
ms-appointments and ms-cold-chain run each on its own node ([deploy/helm/yawar](deploy/helm/yawar/README.md)).

## Build and test

Every module is a top-level folder with its own `pom.xml`, Maven wrapper (`mvnw`, `mvnw.cmd`, `.mvn/`),
`Dockerfile` and `src/`. The root `pom.xml` only lists the modules (`yawar-platform` first), so the whole
backend builds in one command:

```bash
./mvnw verify                     # every module: unit + integration tests + JaCoCo 70 % gate (what CI runs)
./mvnw -pl ms-donors -am verify   # one module plus the modules it depends on (yawar-platform)
```
A module can also be built from its own folder (`cd ms-donors && ./mvnw verify`) once the modules it depends
on are in `~/.m2` (`./mvnw -pl yawar-platform install` from the root).

The Makefile wraps the test layers; `S=<folder>` limits them to one module:

```bash
make test S=ms-donors        # unit tests (*Test)
make test-it S=ms-donors     # integration tests with Testcontainers (*IT), Docker must be running
make acceptance S=ms-donors  # one test per Gherkin scenario (*AcceptanceIT, named hu01_sc1_…)
make contract S=ms-donors    # OpenAPI/AsyncAPI contract tests (*ContractIT)
make coverage S=ms-donors    # all tests + gate; prints line coverage and the JaCoCo HTML report path
make e2e                     # API-level end-to-end tests against the running stack (see below)
make load                    # k6 smoke load test against the running stack (load-tests/README.md)
```

### End-to-end tests (`e2e-tests/`)
REST Assured tests through the API Gateway against the real stack: `make up PROFILE=platform && make keycloak-import && make e2e`
(details, variables and the reason for the temporary `yawar-e2e` Keycloak client in [`e2e-tests/README.md`](e2e-tests/README.md)).
The module is standalone and only joins the aggregator under the `e2e` profile, so `./mvnw verify` at the root never needs the stack.

A new module: create the folder (name exactly as in Jira) and add it to `<modules>` in the root `pom.xml`.
Its pom must define `<skipTests>false</skipTests>` and `<skipUTs>${skipTests}</skipUTs>`, configure surefire with
`<skipTests>${skipUTs}</skipTests>` (so `-DskipTests` still skips everything)
(unit tests `*Test`), failsafe for `*IT`, and JaCoCo `prepare-agent` + `report` + `check` (LINE covered
ratio ≥ 0.70) at `verify`.

## CI (`.github/workflows/ci.yml`)

Runs on every pull request and push to `dev`, `qa` and `production`:

| Job | Steps | Gate |
|---|---|---|
| `security` (check "lint and security") | gitleaks (whole history), Trivy filesystem scan; `check-executable-scripts.sh` requires mode 100755 on every tracked `*.sh` | secrets, HIGH/CRITICAL dependency with a fix (V-03); a shell script without the executable bit |
| `terraform` | `make tf-check`: `terraform fmt`, `validate` and `test` with a mocked AWS provider, and the unit tests of the nightly-stop Lambda (nothing is applied) | unformatted, invalid or failing infrastructure code |
| `unit` (UT) | `./mvnw verify -DskipITs -Djacoco.skip=true`: surefire `*Test` of every module; results table in the job page, check "unit results" (totals, failed and skipped tests by name), JUnit XML artifact `unit-test-reports` | test failures |
| `functional` (FT) | `./mvnw verify`: failsafe `*IT`, `*AcceptanceIT`, `*ContractIT` with Testcontainers (the cheap unit tests run again so JaCoCo merges both); results table, check "functional results", coverage table, artifacts `functional-test-reports` and `coverage-reports` | test failures, coverage < 70 % per module (V-01) |
| `ci` | the required status check: passes only if `security`, `unit` and `functional` succeeded (it reports a failure, not "skipped", when one fails) | gate |
| `e2e` | `docker compose` (profile `platform`, config from `deploy/local/e2e-config`, random secrets from `.github/scripts/e2e-env.sh`) → `make keycloak-import` → `make e2e`; logs with secrets redacted on failure; always `down -v`; check "e2e results", artifact `e2e-test-reports` | end-to-end failures (reported on its own, not part of `ci` yet) |
| `load` (check "load (k6)") | same stack as `e2e` → `make load` (k6 smoke, 20 users × 1 min); table in the job summary, check "load (k6) results" (one test case per threshold, from `results/junit.xml`); artifact `load-test-reports` | p95 ≥ 3 s or errors ≥ 1 % (reported on its own, not part of `ci`) |
| `images` | `.github/scripts/build-images.sh`: builds the image of every module with a Dockerfile (repository root as context when it copies `yawar-platform`) and scans it with Trivy; runs after `ci` | HIGH/CRITICAL image vulnerability with a fix (V-03) |

No job of `ci` ends as skipped in a pull request: a job with nothing to do (no Java module or stack touched, not a job
of the part of the promotion to production) skips its steps and says so in its summary. A pull request to `qa` or
`production` tests every module and runs `e2e` and `load` whatever changed. The test checks are published by
`dorny/test-reporter` (pinned by commit SHA, `checks: write` only in those jobs); jobs that only run on a push to
`qa` or `production` are in `deploy.yml` and `release.yml`.

Images are tagged `yawar/<module>:<commit SHA>`; the `images` job does not push them.
Both Trivy scans use Trivy 0.70.0; every action is pinned by commit SHA and the gitleaks download is checksum-verified.
Runs of a pull request cancel the previous run of that pull request; runs on `dev`, `qa` and `production` are never
cancelled.
Run the same checks locally: `.github/scripts/coverage-summary.sh` after `make coverage`, and
`.github/scripts/build-images.sh [module]` (Docker must be running).

## qa and production

Merging into `qa` or `production` deploys that environment (`.github/workflows/deploy.yml`); `dev` never touches AWS.
Nothing is applied from a laptop.

| | qa | production |
|---|---|---|
| AWS Academy account | A | B |
| Nodes | one for the platform and one per microservice + bastion | three for the platform and one per microservice + bastion |
| Entry point | Elastic IP of the node | network load balancer with the Elastic IP |
| Helm values | `deploy/helm/yawar/values-qa.yaml` | `deploy/helm/yawar/values-prod.yaml` |
| Email | Mailpit inside the cluster | real SMTP |
| Approval | none | pull request approval and reviewer of the GitHub environment |
| Images | built from the commit | the digests verified in qa, never rebuilt |
| After the deployment | `qa-verify` | smoke test |

Each session: **Start Lab** of the account, then `make aws-secrets ENV=qa` (or `ENV=production`), which stores the
credentials and deploys that branch again. The URL is in the summary of the run. One-time secrets, backups, the change
of AWS account and what to do when a deployment fails: [docs/DEPLOYMENT.md](docs/DEPLOYMENT.md).

**Promotion.** `dev → qa` is a pull request from `dev`. The first promotion to `production` goes in pull requests by
function (`make release-parts`), described in [docs/BRANCHING.md](docs/BRANCHING.md); the last one is `qa → production`
and creates the tag and the Release.

## Local environment

Shared infrastructure for development, defined in [deploy/local/compose.yaml](deploy/local/compose.yaml).

**Requirements:** Docker (Docker Desktop with WSL integration on Windows), GNU make, bash.

### Start
```bash
make up        # first run copies deploy/local/.env.example to deploy/local/.env (images of modules are rebuilt)
make ps        # every service must show "(healthy)"
```
`make up` waits until every container is healthy (timeout 5 min; the first run pulls the images).
Local credentials live in `deploy/local/.env` (git-ignored). Edit that file, never `.env.example`.

### Services and URLs
| Service | URL / port | Credentials (`deploy/local/.env`) |
|---|---|---|
| PostgreSQL 16 | `localhost:5432` — databases `donors_db`, `keycloak_db` | admin `POSTGRES_USER`; one owner role per database (`DONORS_DB_USER`, ...) |
| Keycloak | http://localhost:8080 (admin console at `/admin`), realm `yawar-dev` applied from [deploy/keycloak](deploy/keycloak/README.md) | `KEYCLOAK_ADMIN_USER` / `KEYCLOAK_ADMIN_PASSWORD` |
| RabbitMQ 4.2 | AMQP `localhost:5672`, UI http://localhost:15672 — vhosts `yawar-dev`, `yawar-qa` | `RABBITMQ_USER` / `RABBITMQ_PASSWORD` |
| Mailpit | SMTP `localhost:1025`, UI http://localhost:8025 | none (accepts any SMTP auth) |
| Eureka (`PROFILE=platform`) | dashboard http://localhost:8761 · registry `/eureka/apps` | `EUREKA_USER` / `EUREKA_PASSWORD` |
| ms-donors (`PROFILE=platform`) | http://localhost:8081 · `/health/ready` · `/v3/api-docs` · `/swagger-ui/index.html` | Keycloak token (realm `yawar-dev`, role `donor`) |
| ms-appointments (`PROFILE=platform`) | http://localhost:8082 · `/health/ready` · `/v3/api-docs` · database `appointments_db` (`APPOINTMENTS_DB_*`; an older PostgreSQL volume needs the one-off step in `deploy/local/.env.example`) | Keycloak token (realm `yawar-dev`, roles `donor`, `recruitment`, `administrator`) |
| ms-cold-chain (`PROFILE="platform coldchain"`) | http://localhost:8083 · `/health/ready` · `/v3/api-docs` · TimescaleDB `localhost:5433` (`coldchain_db`), Kafka `localhost:29092` (`coldchain.readings`), Mosquitto `localhost:1883` (`yawar/coldchain/+/temp`, accounts `MQTT_*`, never anonymous) · the profile is not part of `platform` | Keycloak token (realm `yawar-dev`, role `logistics`); `TIMESCALE_ADMIN_PASSWORD`, `COLDCHAIN_DB_*`, `MQTT_*` in `.env` |
| Cold-chain dashboard (`PROFILE="platform coldchain coldchain-grafana"`, YAW-244) | http://localhost:3001 (its own Grafana, dashboard "Yawar cold chain" provisioned from [deploy/grafana](deploy/grafana/README.md)) · read-only role `grafana_reader` on `coldchain_db` · not part of the default stack | `admin` / `GRAFANA_ADMIN_PASSWORD`; `GRAFANA_DB_PASSWORD` in `.env` |
| API Gateway (`PROFILE=gateway` or `platform`) | http://localhost:8000 · `/api/v1/donors/**`, `/api/v1/donation-points/**`, `/api/v1/appointments/**` · `/health/ready` ([api-gateway](api-gateway/README.md)) | Keycloak token (realm `yawar-dev`); 60 requests/minute per user |
| Redis 8 | `localhost:6379` (rate limiter state) | `REDIS_PASSWORD` |
| Config Server (`PROFILE=platform`) | http://localhost:8888/config/ms-donors/dev · `POST /busrefresh` | read: `CONFIG_SERVER_USER` / `CONFIG_SERVER_PASSWORD` · refresh: `CONFIG_ADMIN_USER` / `CONFIG_ADMIN_PASSWORD` |
| Grafana otel-lgtm | Grafana http://localhost:3000 (traces in Tempo, logs in Loki, metrics in Prometheus); OTLP gRPC `localhost:4317`, HTTP `localhost:4318` | none (anonymous admin, bound to 127.0.0.1) |

### Everyday commands
```bash
make logs               # follow all logs
make logs S=keycloak    # one service
make psql               # psql as admin on the "postgres" database
make psql DB=donors_db  # psql on a specific database
make psql SQL='\l'      # run a single command (here: list databases)
```

### Stop and reset
```bash
make down      # stop containers, keep data (volumes)
make reset     # stop containers and DELETE all local data; next `make up` starts clean
```
The PostgreSQL init script only runs on an empty volume: after changing database names or users in
`.env`, run `make reset`.

### Troubleshooting
- All ports are published on `127.0.0.1` only (the dummy credentials are public), so the services are
  reachable from the host but not from the local network.
- `ports are not available ... 5432`: another PostgreSQL already uses the port (on Windows, check for
  `postgresql-x64-*` services). Stop it, or set another host port in `deploy/local/.env`, e.g.
  `POSTGRES_PORT=5433`. The same works for every `*_PORT` variable.
- `make up` warns when `.env.example` is newer than your `.env`: copy any new keys into `.env`.
- RabbitMQ keeps restarting after pulling the 4.2 upgrade: the volume still holds 3.13 data, which 4.2
  cannot start from. Run `make reset` once (it deletes the local data), then `make up`.

### Optional profiles
Compose profiles, started with `make up PROFILE=<name>`: `platform` (config-server, discovery-service, api-gateway
and ms-donors; the images are built from the module folders), `ad` (Samba AD `yawar.lab` with 10 staff users: `make up PROFILE=ad && make ad-seed && make ad-test`, see [deploy/ad](deploy/ad/README.md)) and `gateway` (config-server,
discovery-service and the API Gateway only).
The config server reads `~/yawar/yawar-config` (`CONFIG_SERVER_PROFILES=native`, default) or the private repo
`yawar-uce/yawar-config` (`=git` plus `CONFIG_GIT_TOKEN` in `deploy/local/.env`).
`automation` adds n8n with its demo workflow ([deploy/n8n](deploy/n8n/README.md)): `make up PROFILE="platform automation"`.

## Local Kubernetes (kind)

A single-node [kind](https://kind.sigs.k8s.io/) cluster to try the Helm chart and Kubernetes manifests
before AWS. Defined in [deploy/kind/](deploy/kind/).

**Requirements:** Docker, kind, kubectl.

```bash
make kind-up      # cluster "yawar" + local registry localhost:5001 + namespaces (safe to re-run)
make kind-smoke   # nodes Ready, namespaces present, push an image to localhost:5001 and run it
make kind-down    # delete the cluster and the registry container (pushed images are kept)
make kind-down KEEP_REGISTRY=1   # keep the registry container running
make kind-down PURGE_REGISTRY=1  # also delete the pushed images (volume yawar-registry-data)
```
`make kind-up` also recovers after a Docker Desktop or WSL restart: it starts the stopped registry and
node containers again.

| Item | Value |
|---|---|
| Cluster / kubectl context | `yawar` / `kind-yawar` (`make kind-up` always sets it as the current context) |
| Node | 1 control-plane, label `ingress-ready=true`, host ports `127.0.0.1:80` and `127.0.0.1:443` for an ingress controller |
| Registry | container `yawar-registry` (`registry:3.1.2`), `localhost:5001` from the host; the cluster pulls `localhost:5001/<image>` from it |
| Namespaces | `yawar-dev`, `yawar-qa`, labels `app.kubernetes.io/part-of=yawar`, `yawar.io/env=<env>`; Pod Security `enforce=baseline`, `warn/audit=restricted` |

Use the registry like this:
```bash
docker tag my-image:dev localhost:5001/yawar/my-image:dev
docker push localhost:5001/yawar/my-image:dev
kubectl --context kind-yawar -n yawar-dev run demo --image=localhost:5001/yawar/my-image:dev
```
If ports 80 or 443 are already taken on the host, `make kind-up` fails while it creates the cluster.
Free the port, or change `hostPort` in `deploy/kind/cluster.yaml` locally.

## Workflow
See [docs/BRANCHING.md](docs/BRANCHING.md): `feature/YAW-xx` → `dev` → `qa` → `production`.
Promotion to `production` requires the professor's approval (a branch ruleset in GitHub, not a CI check).
