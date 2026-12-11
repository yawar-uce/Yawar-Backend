# deploy/helm/yawar

Umbrella chart of one Yawar environment (YAW-219): `config-server`, `discovery-service`, `api-gateway` and `ms-donors`
(shared chart [`../yawar-service`](../yawar-service/README.md), one alias each) plus Keycloak and its realm config Job,
PostgreSQL, RabbitMQ, Redis, Samba AD with the 10 staff users, the web app (nginx), Mailpit (qa only), n8n
([demo workflow](../../n8n/README.md)), logs, traces and metrics ([Observability](#observability)) and the Ingress
(`/` web, `/api` and `/ws` API Gateway, `/auth` Keycloak, `/n8n` n8n, `/grafana` Grafana). Release name `yawar`, one
namespace per environment.

| Values file | Namespace | Differences |
|---|---|---|
| `values-qa.yaml` | `yawar-qa` | realm and vhost `yawar-qa`, Mailpit for Keycloak, one replica of everything; n8n sends real email (Secret `n8n-smtp`) |
| `values-prod.yaml` | `yawar-production` | realm and vhost `yawar-production`, 2 replicas of the gateway and ms-donors, real email: Keycloak from the Secret `keycloak-smtp` |
| (all) `ms-appointments` | same namespace | `ms-appointments.enabled: false` in `values.yaml` (YAW-237): the Deployment is not rendered. Before enabling it, the cluster needs `appointments_db` and its owner role in PostgreSQL (the init script only runs on an empty volume) and the Secret `ms-appointments-secrets` (`APPOINTMENTS_DB_URL`, `_USER`, `_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`), which `create-secrets.sh` does not create yet |
| `values-rds.yaml` | any | overlay, [RDS mode](#rds-mode) (ADR-050): no in-cluster PostgreSQL; the services, Keycloak and n8n use the RDS endpoint. Not used by default |
| `values-kind.yaml` | `yawar-qa` (local) | on top of qa: local images, `http://localhost`, local configuration, no n8n, no observability |

## Required values
| Value | Example |
|---|---|
| `global.publicUrl` | `https://yawar-qa-<ip>.sslip.io` (no path). Builds `KEYCLOAK_ISSUER_URI` (`<url>/auth/realms/yawar-<env>`), the redirect URIs and the CORS origins |
| `global.image.registry` | `<account>.dkr.ecr.<region>.amazonaws.com` |
| `global.image.tag` | commit SHA |
| `web.image.tag` | commit SHA of Yawar-Frontend (the web image comes from that repository) |

The web container reads `API_URL`, `KEYCLOAK_URL`, `REALM` and `CLIENT_ID` at start (`web.env`, built from
`global.publicUrl` and `global.env`).

```bash
create-secrets.sh qa                                   # once; see "Secrets"
helm dependency update deploy/helm/yawar
helm upgrade --install yawar deploy/helm/yawar -n yawar-qa -f deploy/helm/yawar/values-qa.yaml \
  --set global.publicUrl=https://<host> --set global.image.registry=<registry> --set global.image.tag=<sha> \
  --wait --timeout 15m
```
The files in `files/` are links to the ones docker compose and keycloak-config-cli use (realms, database and vhost
scripts, AD seed and users): edit the originals. Check out the repository with symbolic links (Linux, WSL).

## Secrets
The chart reads these Secrets and creates only `samba-ad-tls` (lab CA of the directory, generated on the first install
and kept; Keycloak trusts it). [`create-secrets.sh <qa|production> [namespace]`](create-secrets.sh) generates the
missing ones with random passwords and never changes an existing one (except `n8n-smtp`, `keycloak-smtp` and the n8n
login when it is given).

| Secret | Content |
|---|---|
| `postgres-secrets`, `rabbitmq-secrets`, `redis-secrets` | database, broker and cache credentials |
| `keycloak-secrets` | Keycloak administrator |
| `grafana-secrets` | Grafana administrator |
| `samba-ad-secrets` | AD administrator, `svc.keycloak` and `passwords.env` with the 10 staff passwords |
| `config-server-secrets` | HTTP Basic users, broker credentials and `CONFIG_GIT_TOKEN` (environment variable of the script) |
| `discovery-service-secrets`, `api-gateway-secrets`, `ms-donors-secrets` | credentials of each service; `ms-donors-secrets` also holds `DONORS_BLOOD_TYPE_KEY`, which encrypts the blood types (never change it: in qa and production it comes from the GitHub environment, see [docs/DEPLOYMENT.md](../../../docs/DEPLOYMENT.md#blood-type-key)), and `DONORS_KEYCLOAK_CLIENT_SECRET`, the secret of the Keycloak client `ms-donors`, also read by the realm config Job |
| `postgres-services` | roles of ms-appointments and n8n on PostgreSQL (`APPOINTMENTS_DB_*`, `N8N_DB_*`), used by the RDS bootstrap Job, by n8n and, in RDS mode, by the ms-appointments pod (explicit `secretEnv`, so it cannot disagree with the Job) |
| `rds-master` | RDS mode only: master `username` and `password`, made by `create-secrets.sh` on the node from Secrets Manager (`RDS_MASTER_SECRET_ARN`) or SSM; replaced on every run |
| `keycloak-smtp` (production) | from `SMTP_USER` and `SMTP_PASSWORD`; see [Keycloak, "Production email"](../../keycloak/README.md) |
| `n8n-smtp` | Gmail server and account of n8n (`SMTP_USER`, `SMTP_PASSWORD`) and recipient (`N8N_ADMIN_EMAIL`) |
| `n8n-secrets` | n8n login (`N8N_OWNER_EMAIL` and `N8N_OWNER_PASSWORD`; default `admin@yawar.lab` and a random password), its encryption key and broker password |
| `keycloak-google` (optional) | `KC_GOOGLE_ENABLED`, `KC_GOOGLE_CLIENT_ID`, `KC_GOOGLE_CLIENT_SECRET` |

## Observability
With `global.observability` (the default; `false` on kind) the chart adds:

- `otel-collector` ([grafana/otel-lgtm](https://github.com/grafana/docker-otel-lgtm)): OpenTelemetry collector, Loki,
  Tempo, Prometheus and Grafana in one pod. The API Gateway and ms-donors send it traces and metrics by OTLP.
- `alloy`: sends the logs of every pod of the namespace to Loki. It reads them through the Kubernetes API with a Role
  limited to the pods and their logs of that namespace.

With `false` the services export nothing, and logs are read with `kubectl logs`.

**Grafana** is at `<publicUrl>/grafana/`, user `admin`, password in the Secret `grafana-secrets` (no anonymous access).
In *Explore*:

| Data source | Query to start with |
|---|---|
| Loki | `{service_name="ms-donors"}` (also `keycloak`, `api-gateway`, `n8n`, ...) |
| Tempo | search by service name `api-gateway` or `ms-donors` |
| Prometheus | `http_server_requests_milliseconds_count`, `jvm_memory_used_bytes` |

The dashboards that come with the image expect other HTTP metric names than the ones of Spring, so their HTTP panels
stay empty; a Yawar dashboard is pending (YAW-92).

Data is kept 72 hours (`observability.retention`; metrics also at most 1 GB) on a volume of 5 GiB. Requests: 640 MiB
for `otel-collector` and 64 MiB for `alloy`; measured locally under 100 traces, logs and metric points per second:
about 500 MiB and 40 MiB.

## RDS mode
Default: PostgreSQL is the in-cluster StatefulSet (`postgres.enabled: true`, `global.database.host: postgres`). With the
overlay [`values-rds.yaml`](values-rds.yaml) the chart does not render it and uses Amazon RDS (ADR-050, Terraform module
`infra/terraform/modules/rds`, off by default):

```bash
helm upgrade --install yawar deploy/helm/yawar -n yawar-qa -f deploy/helm/yawar/values-qa.yaml \
  -f deploy/helm/yawar/values-rds.yaml --set-string global.database.host=<rds_address> ...
```
On the node, `deploy/aws/node-deploy.sh` does this when `RDS_ADDRESS` is set.

| Where | Setting |
|---|---|
| Endpoint, port, TLS | `global.database.host`, `.port`, `.sslMode` (`require`); required, the chart fails without a host |
| Database names | `global.database.names` (`donors_db`, `appointments_db`, `n8n`) feed both the URLs and the Job. Keycloak's name is `KEYCLOAK_DB_NAME` of `postgres-secrets`, read by the Keycloak pod and by the Job |
| PostgreSQL version | `global.database.engineMajor` (default `16`), the same number as `engine_major_version` of the Terraform module (`node-deploy.sh` sets it from the output `rds_engine_major_version`). The Job and `make db-backup` / `db-restore` use `postgres:<engineMajor>-alpine`, so `psql` and `pg_dump` are never older than the server. Images are pinned by tag, not by digest, like every other image of the chart |
| ms-donors, ms-appointments | `DONORS_DB_URL` and `APPOINTMENTS_DB_URL` built from those values in `values-rds.yaml`. User and password are explicit `secretEnv` variables (they win over `<service>-secrets`): ms-donors from `postgres-secrets`, ms-appointments from `postgres-services`, the Secrets the Job reads, so the pod and the Job cannot disagree |
| Keycloak | `KC_DB_URL` from the same values (`?sslmode=...`); user, password and name from `postgres-secrets` |
| n8n | `n8n.database: postgres`: `DB_POSTGRESDB_*` from the values and `postgres-services` (the same Secret and database name as the Job); its workflows move from the volume to the database (the demo workflow is imported again at start) |
| Name `postgres` | a Service of type ExternalName to the endpoint, so URLs that still say `postgres:5432` keep working |

**Databases and roles.** The Job `rds-bootstrap` (hook `pre-install,pre-upgrade`, idempotent) runs
`files/rds/bootstrap-databases.sh` with the Secret `rds-master`: it creates one database and one owner role per service and
sets each role's password from its Secret again (the Secrets are the source of truth). A service whose Secret has no
password yet is skipped. Terraform never creates them: it cannot reach a private instance and would hold the passwords.
Each session sets `log_min_error_statement = panic` and `log_statement = none` and uses terse errors, so a statement that
fails (it contains the role's password) is neither logged by the server nor echoed by `psql`; if the master user may not
set those parameters the Job prints a warning and goes on (ADR-050, open items). Nothing prints a password.
Logs: `kubectl -n <ns> logs job/rds-bootstrap` (the Job is deleted when it succeeds).

**RDS mode is sticky.** `deploy/aws/node-deploy.sh` refuses (non-zero, before any Secret or release is touched) a
deployment without `RDS_ADDRESS` when the Service `postgres` of the namespace is already an ExternalName: it would render
the in-cluster PostgreSQL on an empty volume while the data stays in RDS. The deliberate way back, after a `make
db-backup`, is `RDS_ALLOW_LEAVE_RDS=yes`. With `RDS_ADDRESS` it also stops unless `RDS_MASTER_SECRET_ARN` or
`RDS_MASTER_PASSWORD_PARAMETER` (and `RDS_MASTER_USERNAME`) gives the master login. Tested by
`.github/scripts/test-rds-deploy-guard.sh` (fake kubectl).

**ms-cold-chain.** `coldchain_db` is not on RDS (ADR-049/050); when ms-cold-chain is added it gets its own StatefulSet,
independent of `postgres.enabled`. The chart has no TimescaleDB yet, so today `postgres.enabled: false` removes only this
chart's PostgreSQL.

**Moving an environment.** Switching a running environment from the in-cluster PostgreSQL to RDS needs a backup and a restore
(`make db-backup`, then `DB_MODE=rds make db-restore`, see docs/DEPLOYMENT.md): the in-cluster volume is not copied.

## Realm config Job
`keycloak-config` runs after every install and upgrade (Helm hook) with `IMPORT_CACHE_ENABLED=false`, imports
`yawar-<env>.yaml`, enables the Active Directory federation and then clears Keycloak's user cache
(`deploy/keycloak/import.sh`). Logs: `kubectl -n <ns> logs job/keycloak-config`.

## Local smoke test (kind)
```bash
make up PROFILE=platform && make up PROFILE=ad     # builds the images (once)
docker build -f ../Yawar-Frontend/web/Dockerfile -t yawar/web:local ../Yawar-Frontend
make kind-up && make kind-install                  # needs ../yawar-config
curl -s http://localhost/auth/realms/yawar-qa/.well-known/openid-configuration
```
Remove it with `helm -n yawar-qa uninstall yawar` (volumes and Secrets stay) or `make kind-down`.

## Pending
- The ClusterIssuer `letsencrypt-prod` and the Ingress controller come with the cluster (YAW-215, YAW-219).
