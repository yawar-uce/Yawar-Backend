# deploy/helm/yawar

Umbrella chart of one Yawar environment (YAW-219): `config-server`, `discovery-service`, `api-gateway` and `ms-donors`
(shared chart [`../yawar-service`](../yawar-service/README.md), one alias each) plus Keycloak and its realm config Job,
PostgreSQL, RabbitMQ, Redis, Samba AD with the 10 staff users, the web app (nginx), Mailpit (qa only), n8n
([demo workflow](../../n8n/README.md)) and the Ingress (`/` web, `/api` and `/ws` API Gateway, `/auth` Keycloak,
`/n8n` n8n). Release name `yawar`, one namespace per environment.

| Values file | Namespace | Differences |
|---|---|---|
| `values-qa.yaml` | `yawar-qa` | realm and vhost `yawar-qa`, Mailpit for Keycloak, one replica of everything; n8n sends real email (Secret `n8n-smtp`) |
| `values-prod.yaml` | `yawar-production` | realm and vhost `yawar-production`, 2 replicas of the gateway and ms-donors, real email: Keycloak from the Secret `keycloak-smtp` |
| `values-kind.yaml` | `yawar-qa` (local) | on top of qa: local images, `http://localhost`, local configuration, no n8n |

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
| `samba-ad-secrets` | AD administrator, `svc.keycloak` and `passwords.env` with the 10 staff passwords |
| `config-server-secrets` | HTTP Basic users, broker credentials and `CONFIG_GIT_TOKEN` (environment variable of the script) |
| `discovery-service-secrets`, `api-gateway-secrets`, `ms-donors-secrets` | credentials of each service |
| `keycloak-smtp` (production) | from `SMTP_USER` and `SMTP_PASSWORD`; see [Keycloak, "Production email"](../../keycloak/README.md) |
| `n8n-smtp` | Gmail server and account of n8n (`SMTP_USER`, `SMTP_PASSWORD`) and recipient (`N8N_ADMIN_EMAIL`) |
| `n8n-secrets` | n8n login (`N8N_OWNER_EMAIL` and `N8N_OWNER_PASSWORD`; default `admin@yawar.lab` and a random password), its encryption key and broker password |
| `keycloak-google` (optional) | `KC_GOOGLE_ENABLED`, `KC_GOOGLE_CLIENT_ID`, `KC_GOOGLE_CLIENT_SECRET` |

## Realm config Job
`keycloak-config` runs after every install and upgrade (Helm hook) with `IMPORT_CACHE_ENABLED=false`, imports
`yawar-<env>.yaml` and enables the Active Directory federation. Logs: `kubectl -n <ns> logs job/keycloak-config`.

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
- No OpenTelemetry collector yet: the services log export errors for `otel-collector:4318`.
