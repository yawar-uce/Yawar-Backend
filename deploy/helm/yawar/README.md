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
| (all) `ms-inventory` | same namespace | `ms-inventory.enabled: false` in `values.yaml`: nothing is rendered. It needs the Secret `ms-inventory-secrets` (`INVENTORY_DB_USER`, `_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`), which `create-secrets.sh` creates. `inventory_db` and its owner role are created from that Secret: by the Job `inventory-db` on the in-cluster PostgreSQL, by the Job `rds-bootstrap` in RDS mode. The datasource is built from `global.database` (host, port, name, `sslMode`), so RDS mode needs no extra value |
| (all) `ms-distribution` | same namespace | `ms-distribution.enabled: false` in `values.yaml`: nothing is rendered. Enable it together with `ms-inventory`: without it every request ends REJECTED by the timeout. It needs the Secret `ms-distribution-secrets` (`DISTRIBUTION_DB_USER`, `_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`), which `create-secrets.sh` creates. `distribution_db` and its owner role are created from that Secret: by the Job `distribution-db` on the in-cluster PostgreSQL, by the Job `rds-bootstrap` in RDS mode. The datasource is built from `global.database` (host, port, name, `sslMode`), so RDS mode needs no extra value |
| (all) `ms-traceability` | same namespace | `ms-traceability.enabled: false` in `values.yaml` (YAW-383): nothing is rendered and its image is not published. It needs the Secret `ms-traceability-secrets` (`TRACEABILITY_DB_USER`, `_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`), which `create-secrets.sh` creates. `traceability_db` and its owner role are created from that Secret: by the Job `traceability-db` on the in-cluster PostgreSQL, by the Job `rds-bootstrap` in RDS mode. Before it is enabled, Terraform needs an ECR repository `yawar/ms-traceability` and room for 100m of CPU and 512 to 768 Mi on a node ([ms-traceability](../../../ms-traceability/README.md#before-it-is-deployed)) |
| (all) `ms-notifications` | same namespace | `ms-notifications.enabled: false` in `values.yaml` (YAW-392): nothing is rendered and its image is not published. It needs `redis` and the Secret `ms-notifications-secrets`, which `create-secrets.sh` creates: login of the database, `NOTIFICATIONS_CONTACT_KEY` (generated once, it must never change), the Telegram bot if one is given, the mail server (Mailpit in qa, the account of `keycloak-smtp` in production), `REDIS_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`. `notifications_db` and its owner role are created from that Secret: by the Job `notifications-db` on the in-cluster PostgreSQL, by the Job `rds-bootstrap` in RDS mode. Terraform needs the same as for ms-traceability ([ms-notifications](../../../ms-notifications/README.md#before-it-is-deployed)) |
| (all) `ms-cold-chain`, `timescaledb`, `kafka`, `mosquitto` | same namespace | all four `enabled: false` in `values.yaml` (YAW-241, ADR-049): nothing is rendered, the default render of qa and production is unchanged. Enable them together. They need the Secrets `ms-cold-chain-secrets` (`COLDCHAIN_DB_USER`, `_PASSWORD`, `MQTT_USER`, `_PASSWORD`, `RABBITMQ_*`, `CONFIG_SERVER_*`, `EUREKA_*`), `timescaledb-secrets` (`POSTGRES_PASSWORD`, `COLDCHAIN_DB_USER`, `COLDCHAIN_DB_PASSWORD`) and `mosquitto-secrets` (`MQTT_INGESTOR_USER`, `_PASSWORD`, `MQTT_SENSOR_USER`, `_PASSWORD`), which `create-secrets.sh` does not create yet. `coldchain_db` is on the in-cluster TimescaleDB (a StatefulSet, 2 Gi) and never on RDS, also in RDS mode. One replica of ms-cold-chain only: its MQTT client id is fixed. QA memory: the four request 1296 Mi together (about 0.9 GiB used idle, measured), see ADR-049 |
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
| `coldchain-grafana-secrets` | `COLDCHAIN_GRAFANA_DB_PASSWORD`: password of the read-only database role of the cold-chain dashboard (only used when `observability.coldChain.enabled`) |
| `samba-ad-secrets` | AD administrator, `svc.keycloak` and `passwords.env` with the 10 staff passwords |
| `config-server-secrets` | HTTP Basic users, broker credentials and `CONFIG_GIT_TOKEN` (environment variable of the script) |
| `discovery-service-secrets`, `api-gateway-secrets`, `ms-donors-secrets` | credentials of each service; `ms-donors-secrets` also holds `DONORS_BLOOD_TYPE_KEY`, which encrypts the blood types (never change it: in qa and production it comes from the GitHub environment, see [docs/DEPLOYMENT.md](../../../docs/DEPLOYMENT.md#blood-type-key)), and `DONORS_KEYCLOAK_CLIENT_SECRET`, the secret of the Keycloak client `ms-donors`, also read by the realm config Job |
| `postgres-services` | roles of ms-appointments and n8n on PostgreSQL (`APPOINTMENTS_DB_*`, `N8N_DB_*`), used by the RDS bootstrap Job, by n8n and, in RDS mode, by the ms-appointments pod (explicit `secretEnv`, so it cannot disagree with the Job) |
| `rds-master` | RDS mode only: master `username` and `password`, refreshed on the node from Secrets Manager (`RDS_MASTER_SECRET_ARN`) or SSM by `rds_refresh_master_secret` (`deploy/aws/node-lib.sh`) at every deployment in RDS mode and at the start of every `make db-backup` / `make db-restore`, because RDS rotates the password |
| `keycloak-smtp` (production) | from `SMTP_USER` and `SMTP_PASSWORD`; see [Keycloak, "Production email"](../../keycloak/README.md) |
| `n8n-smtp` | Gmail server and account of n8n (`SMTP_USER`, `SMTP_PASSWORD`) and recipient (`N8N_ADMIN_EMAIL`) |
| `n8n-secrets` | n8n login (`N8N_OWNER_EMAIL` and `N8N_OWNER_PASSWORD`; default `admin@yawar.lab` and a random password), its encryption key and broker password |
| `ms-campaigns-secrets`, `mongodb-secrets` | account of ms-campaigns on MongoDB (`CAMPAIGNS_DB_USER`, `CAMPAIGNS_DB_PASSWORD`, the same in both), the MongoDB administrator (`MONGO_INITDB_ROOT_*`, only in `mongodb-secrets`) and `CAMPAIGNS_CONTACT_KEY`, the key the donor ids are hashed with: never change it, or the donors invited before are not recognized |
| `ms-analytics-secrets`, `clickhouse-secrets` | account of ms-analytics on ClickHouse (`ANALYTICS_DB_USER`, `ANALYTICS_DB_PASSWORD`; the same values as `CLICKHOUSE_USER`, `CLICKHOUSE_PASSWORD`), kept once created; broker, Config Server and Eureka logins. No AWS key |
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

**Cold-chain dashboard** (YAW-244, off by default): `--set observability.coldChain.enabled=true` (needs `timescaledb.enabled`)
provisions the dashboard "Yawar cold chain" and a PostgreSQL data source on `coldchain_db` in this Grafana, from the same
files as the compose profile `coldchain-grafana` ([deploy/grafana](../../grafana/README.md)). The data source logs in as the
read-only role `grafana_reader`, which the post-install Job `coldchain-grafana-reader` creates once the tables of
ms-cold-chain exist (password in `coldchain-grafana-secrets`); the plugin `grafana-postgresql-datasource` is taken out of
`disabledPlugins` and the pod restarts when the dashboard changes. With `false` nothing is rendered.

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
(`make db-backup ENV=qa`, then the chart in RDS mode, then `make db-restore ENV=qa DB_MODE=rds FILE=...`, see
[Backup and restore](#backup-and-restore-with-rds)): the in-cluster volume is not copied.

### Backup and restore with RDS
Two layers, for different failures:

| Layer | Covers | How |
|---|---|---|
| RDS automated backups (primary, V-13) | a bad deploy, a deleted row, a lost instance **in the same account** | daily snapshot plus transaction logs, `rds_backup_retention_days` (qa 1, production 7); point-in-time recovery to a **new** instance, see the [module README](../../../infra/terraform/modules/rds/README.md#restore-from-rds-backups) |
| `make db-backup` / `make db-restore` (portable) | moving to another lab account, rehearsing a restore, a copy outside RDS | one `pg_dump -Fc` per database, encrypted with your passphrase |

`DB_MODE=rds` (default `in-cluster`) makes both scripts work against RDS:

```bash
make db-backup  ENV=qa DB_MODE=rds                              # encrypted file in backups/
make db-restore ENV=qa DB_MODE=rds FILE=backups/qa-<time>.tar.gpg
```
`make db-restore` prints the mode and the target host (the RDS endpoint, or `postgres-0` of the namespace) and asks you to
type the environment name before it replaces anything.
- The instance is private, so the node starts a short-lived Pod `yawar-db-tools` (`postgres:<engineMajor>-alpine`, the
  version the chart recorded on the Service `postgres`; `DB_TOOLS_IMAGE` overrides) in the environment's namespace. First it
  refreshes the Secret `rds-master` from Secrets Manager (or SSM), so a rotated master password does not break the run:
  with no variables it asks RDS for the instance `yawar-<env>-postgres`. The Pod reads the login from that Secret by
  reference, reaches RDS through the Service `postgres` with TLS and is deleted when the script ends. `pg_dumpall` is not used: RDS does not allow it, so
  there is one custom-format dump per database (`donors_db`, `appointments_db`, `keycloak`, `n8n`); the internal database
  `rdsadmin` is skipped. Roles are not dumped: the Job `rds-bootstrap` creates them from the Secrets.
- **Where the dump goes.** Unchanged: the node encrypts the archive with GnuPG (AES-256, passphrase from an SSM
  SecureString) and uploads it to the private, versioned downloads bucket in S3, then `make db-backup` downloads it to
  `backups/` and deletes it from the bucket. S3 is available in the lab, the bucket already exists, only ciphertext
  leaves the node, and nothing depends on RDS being reachable from outside. RDS snapshots cannot do this job: they
  cannot be shared with another Academy account (the `aws/rds` key).
- `make db-restore` stops the writers (the Deployments and the n8n StatefulSet), drops and recreates each database
  with its owner (the master user must be a member of the owner role: `rds-bootstrap` does that, so deploy first),
  restores, checks the row counts and the blood type key, and starts the writers again.
- The cold chain database (`coldchain_db`, in-cluster TimescaleDB, ADR-049) is not on RDS and is not part of the RDS
  dump; it needs its own dump once ms-cold-chain is in the chart.
- Not run against a real RDS instance yet: the first rehearsal in a lab account must also check that `drop database`
  and `create database ... owner` are allowed to the master user under AWS Academy.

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

## ms-campaigns and MongoDB
`ms-campaigns.enabled` is `false` in every values file: no environment runs it yet, and its image is not published
while it is off. Turning it on renders the service and, with it, MongoDB (`templates/mongodb.yaml`): a StatefulSet of
one node that is a replica set with access control, started by the scripts of the local stack
(`deploy/local/mongodb`, linked from `files/mongodb`). `.github/scripts/test-campaigns-chart.sh` checks both states
without a cluster. It has never been installed: before an environment turns it on it needs a node with 1.3 GiB to
spare (768 Mi + 512 Mi of limits) and 2 Gi of disk, the routes in the edge, and a first run in the kind smoke test.

## ms-analytics and ClickHouse
`ms-analytics.enabled` is `false` in every values file: no environment runs it yet, and its image is not published
while it is off. Turning it on renders the service and, with it, ClickHouse (`templates/clickhouse.yaml`): a
StatefulSet of one node, with only its HTTP interface, started by the entrypoint and with the settings of the local
stack (`deploy/local/clickhouse`, linked from `files/clickhouse`), which refuse the account `default`.
`.github/scripts/test-analytics-chart.sh` checks both states without a cluster.

- **The weekly training has no CronJob.** The service asks for it on its own schedule (`ANALYTICS_TRAINING_CRON`,
  every day at 06:00 in America/Guayaquil); the run of a week is one whoever asks, and the queue lets one replica
  train at a time. A CronJob would be one more who asks, with one more image to keep.
- **The monthly archive** goes to an `emptyDir` (`/var/lib/yawar/archive`): the files are lost with the pod. The
  durable store is the bucket (`ANALYTICS_ARCHIVE_STORE=s3`), which needs Terraform first.
- It has never been installed: before an environment turns it on it needs a node with 1.8 GiB to spare (768 Mi +
  1 Gi of limits) and 5 Gi of disk, the routes in the edge, and a first run in the kind smoke test. Whether the
  ClickHouse image starts as user 101 with these mounts is checked only there.

## Pending
- The ClusterIssuer `letsencrypt-prod` and the Ingress controller come with the cluster (YAW-215, YAW-219).

## One node per microservice
`values-qa.yaml` and `values-prod.yaml` give ms-donors, ms-appointments and ms-cold-chain a `nodeSelector` and a
toleration for `yawar.io/service`; TimescaleDB, Kafka and Mosquitto (and, in qa only, the simulator) share the cold-chain
node, and everything else stays on the platform nodes. Terraform creates the nodes (`service_nodes` of
`infra/terraform/envs/<environment>`: two `t3.medium` and one `t3.large`); the step "Join the service nodes" of
`deploy.yml` lets them join, labels and taints them.

In qa only (YAW-370), `values-qa.yaml` also enables ms-inventory and ms-distribution, always together, on one more
`t3.medium` that both share: its label and taint are `yawar.io/service=supply-chain`, the name of neither service.
Production does not render them.
