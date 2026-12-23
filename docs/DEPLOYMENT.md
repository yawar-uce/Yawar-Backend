# Deployment

Merging into `qa` or `production` deploys that environment from GitHub Actions
([deploy.yml](../.github/workflows/deploy.yml)). Nothing is applied from a laptop.

| | qa | production |
|---|---|---|
| AWS Academy account | A | B |
| Nodes | one `t3.large` for the platform, one node per microservice (ms-inventory and ms-distribution, which only qa runs, share one: `supply-chain`) + bastion (SSH only) | three `t3.large` for the platform, one node per microservice + bastion, no nightly stop |
| Entry point | Elastic IP of the node | network load balancer (TCP 80/443) on the two workers, with the Elastic IP |
| Approval | none | required reviewer of the GitHub environment |
| Images | built from the commit (or kept if already in ECR) | the digests verified in qa, never rebuilt |
| After the deployment | `qa-verify` | smoke test |

## What you do each session
1. **Start Lab** (the account of the environment) and copy its credentials (AWS Details) to `~/.aws/credentials`.
2. `make aws-secrets ENV=qa` (or `ENV=production`) in Yawar-Backend: stores the credentials **and deploys** that
   branch again (YAW-231), which also starts the instances the lab stopped. That is all a new session needs.
3. To ship new code, **merge** the promotion PR (`dev → qa`, then `qa → production`) in Yawar-Frontend and
   Yawar-Backend: the merge deploys. If you refresh the credentials just before a merge, use
   `make aws-secrets ENV=qa DEPLOY=0` so the environment is not deployed twice.

The URL and the public IP are in the summary of the run. They stay the same between sessions.

## One-time setup
GitHub → Settings → Environments of Yawar-Backend (`qa` and `production`):

| Name | Kind | Environment | Value |
|---|---|---|---|
| `ADMIN_CIDR` | secret | both | your public IP as `x.x.x.x/32` (the only address with SSH). Change it when your IP changes |
| `CONFIG_GIT_TOKEN` | secret | both | read-only fine-grained token of `yawar-uce/yawar-config` |
| `SMTP_USER`, `SMTP_PASSWORD` | secrets | both | Gmail address and [app password](../deploy/keycloak/README.md): n8n, and Keycloak in production |
| `N8N_ADMIN_EMAIL` | secret | both | who n8n notifies (a secret so the address never shows in the public run logs) |
| `N8N_OWNER_EMAIL`, `N8N_OWNER_PASSWORD` | secrets | both | [n8n login](../deploy/n8n/README.md): 8 to 64 characters, a number and an uppercase letter |
| `DONORS_BLOOD_TYPE_KEY` | secret | both | key of the blood types: written by `make blood-key-export` or `make blood-key-new`, never by hand ([Blood type key](#blood-type-key)) |
| `DONORS_KEYCLOAK_CLIENT_SECRET` | secret | both | secret of the Keycloak client `ms-donors`, which deletes donor accounts ([Keycloak](../deploy/keycloak/README.md#account-deletion-yaw-41-hu-05)): 32 or more letters and digits, a different one per environment |
| `SMTP_FROM` | variable | production (optional) | sender of Keycloak's email, if it differs from `SMTP_USER` (n8n sends from `SMTP_USER`) |
| `PUBLIC_HOST` | variable | both (optional) | domain of that environment, with DNS A records to every public IP; empty: `sslip.io` ([Custom domain](#custom-domain)) |
| `AWS_REGION` | variable | optional | default `us-east-1` |
| `AWS_*` credentials | secrets | both | written by `make aws-secrets` every session |

```bash
gh secret set ADMIN_CIDR --env qa           # <your-ip>/32
gh secret set N8N_OWNER_EMAIL --env qa
gh secret set N8N_OWNER_PASSWORD --env qa
gh secret set CONFIG_GIT_TOKEN --env qa      # asks for the value
gh secret set SMTP_USER --env qa             # same three for production
gh secret set SMTP_PASSWORD --env qa
gh secret set N8N_ADMIN_EMAIL --env qa
# generated and stored without being shown; the same line with --env production
openssl rand -hex 32 | tr -d '\n' | gh secret set DONORS_KEYCLOAK_CLIENT_SECRET --env qa
```
To rotate `DONORS_KEYCLOAK_CLIENT_SECRET`, set it again, deploy, and restart the pods that read it:
`kubectl -n yawar-<environment> rollout restart deployment/ms-donors`.
`production` already requires a reviewer; both environments accept only their own branch.

## Blood type key
`donors_db` keeps the blood types encrypted with `DONORS_BLOOD_TYPE_KEY`. The key lives in the GitHub environment, so it
survives a change of AWS account; the deployment copies it into the cluster and **stops** if the cluster holds a
different one. Set it once per environment, **before the first deployment that needs it**:

| The environment | Command (from WSL or Linux) |
|---|---|
| already runs and generated its own key | `make blood-key-export ENV=qa` (lab running; the value is never printed) |
| has no data yet (or its cluster has no key: the command above says so) | `make blood-key-new ENV=qa` |

Neither command replaces an existing secret, and a GitHub secret cannot be read back. Losing the key means losing the
stored blood types.

## Database backup
With the lab of the environment running, from WSL or Linux:

```bash
make aws-secrets ENV=qa DEPLOY=0     # fresh credentials (it also reads them from ~/.aws)
make db-backup ENV=qa                # asks for a passphrase twice (or set BACKUP_PASSPHRASE)
```
It saves `backups/<env>-<UTC time>.tar.gpg` and its `.sha256` (ignored by git). The node dumps every database of the
environment's PostgreSQL, the n8n workflows and the Keycloak administrator password, and encrypts them with the
passphrase (gpg, AES-256) before they leave; the file crosses the private downloads bucket and is deleted from it.
Keep the passphrase and the file: **without the passphrase the backup cannot be read**, and the blood types inside it
also need `DONORS_BLOOD_TYPE_KEY` of the environment.

## Change of AWS account
Everything that must survive: the databases (a backup) and `DONORS_BLOOD_TYPE_KEY` (already in the GitHub
environment, see [Blood type key](#blood-type-key)). Run it from WSL or Linux, example for qa:

1. **Old account, lab running:** `make db-backup ENV=qa`. Keep the file, its `.sha256` and the passphrase.
2. **New account:** copy its lab credentials to `~/.aws/credentials`, then `make aws-secrets ENV=qa`: it stores them
   in GitHub and deploys an empty environment with the same key. Wait until the deployment succeeds.
3. `make db-restore ENV=qa FILE=backups/qa-<time>.tar.gpg` and type `qa` to confirm. It stops `ms-donors` and
   Keycloak, replaces the databases, checks the row counts, starts them and reports whether the key reads the stored
   blood types.
4. Deploy again so Keycloak gets the new addresses: `gh workflow run deploy.yml --ref qa`.
5. With a custom domain, point its DNS records to the new IPs (they are in the job summary); `PUBLIC_HOST` stays.
6. Check: sign in as a donor that had a blood type and open the profile; the value is the same.

What does not move: Active Directory users are recreated by the new environment (staff sign in with the new
passwords), n8n execution history, logs and metrics, and messages waiting in RabbitMQ (the unsent ones of the outbox
are in the database and are sent again).

## What the workflow does
1. Checks the settings and credentials, and waits for `ci` of the commit to succeed.
2. production: finds the successful qa run with the same files and downloads its images.
3. Creates the Terraform state and downloads buckets if missing and applies `infra/terraform/envs/<environment>`; this also starts
   stopped instances.
4. qa: pushes the missing images (`.github/scripts/push-images.sh`) and waits for `yawar/web:<frontend qa commit>`.
   production: copies the verified images into its ECR and checks that the digests are the ones of qa.
5. On the control-plane node through SSM (no SSH): waits for the cluster, checks out this public repository at the
   commit, creates the missing Kubernetes Secrets ([create-secrets.sh](../deploy/helm/yawar/create-secrets.sh): random
   passwords, generated once; the SMTP Secrets and the n8n login are rewritten on every deployment) and runs
   `helm upgrade --install`.
   The config token, the SMTP account, the recipient and the n8n login, the blood type key and the Keycloak client secret travel in an encrypted SSM parameter that is deleted afterwards.
6. Smoke test over HTTPS: web, `/config.js`, Keycloak issuer, API, n8n and Grafana (up, and closed without login).
   Then, on the node: the donor queue of n8n is bound and consumed, and its workflow is active with the addresses of the
   environment ([deploy/n8n/README.md](../deploy/n8n/README.md#operation)).
7. **qa-verify** (qa): Active Directory federation (on the node), then, with n8n stopped, API end-to-end tests, load
   test with 50 users (blocking); n8n starts again once the outbox is drained and its queue emptied. Then it keeps the
   images as the artifact `verified-images` (30 days). The 100-user, stress and throughput tests are not part of the
   deployment: the workflow `stress` runs them by hand (Actions > stress > Run workflow, from the branch `qa`; profiles
   `stress`, `load`, `rpm1k` and `rpm10k`). It does not change qa, nothing requires it, and it refuses to start while a
   deployment to qa is running.
8. Writes the URL and the public IP to the job summary.

## n8n
Both environments run n8n at `<URL>/n8n/` with the demo workflow *donor registers → email to the administrator*. How to
log in, set the recipient and show it working: [deploy/n8n/README.md](../deploy/n8n/README.md).

## Logs, traces and metrics
Grafana is at `<URL>/grafana/` in both environments, user `admin`. The password is generated on the first deployment;
read it on the control-plane node (see "When it fails" for SSH):

```bash
sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-<environment> get secret grafana-secrets \
  -o jsonpath='{.data.GF_SECURITY_ADMIN_PASSWORD}' | base64 -d; echo
```
What to query and how long it is kept: [chart, "Observability"](../deploy/helm/yawar/README.md#observability).

## First deployment
- The ECR repositories are created by step 3, so the `publish` job of Yawar-Frontend fails before it. Merge the
  frontend promotion too, and when the backend run is waiting for the web image (15 minutes), re-run the frontend job.
  If the wait ran out, re-run the backend run afterwards.
- A new node needs about 10 minutes to install Kubernetes.

## Custom domain
Each environment uses `https://yawar-<env>-<ip>.sslip.io` until it gets a domain (YAW-230). One host name per
environment is enough: the web app, the API (`/api`), Keycloak (`/auth`), n8n (`/n8n/`) and Grafana (`/grafana/`)
share it.

1. Deploy once. The job summary shows *Public IP*: qa has one, production one per load balancer zone (two).
2. Send those IPs to whoever manages the domain: one **A record** per IP for the chosen host name (TTL 300 or less),
   e.g. `qa.yawar.<domain>` → qa IP, `yawar.<domain>` → both production IPs.
3. Check it resolves: `nslookup <host>` must answer exactly those IPs.
4. Set the variable and deploy again:
   `gh variable set PUBLIC_HOST --env production --body "yawar.<domain>"` (or `--env qa`), then
   `make aws-secrets ENV=production` (or *Actions → deploy → Run workflow* on that branch).
   The deployment checks the DNS first (`check-domain.sh`, up to 5 minutes) and stops with the exact records to
   create if they do not match, so Let's Encrypt is only asked once the name points here.
5. Point the apps at it in Yawar-Frontend: variable `PUBLIC_URL` of its `qa` environment, and the repository
   variable `PRODUCTION_PUBLIC_URL`, both `https://<host>`.

With a domain the URL survives a change of AWS Academy account: after the new deployment only the A records change.
To go back to sslip.io, delete `PUBLIC_HOST` and deploy again.

## When it fails
| Message | Do |
|---|---|
| credentials are expired | Start Lab, `make aws-secrets ENV=<environment>`, re-run |
| `ci` did not succeed | fix or re-run `ci`, then re-run the deployment |
| web image not in ECR | re-run `publish` in Yawar-Frontend (qa), then re-run |
| node bootstrap did not finish | on the node: `/var/log/yawar-bootstrap.log` (SSM Session Manager or SSH with the lab key) |
| no qa deployment has the same files | promote through `qa` first; the artifact lasts 30 days |
| `donor notifications: ms-donors still has … events to publish` | n8n is stopped: check `ms-donors` and RabbitMQ, then re-run the deployment |
| `donor notifications:` or `n8n check failed` | the message names what is wrong; logs: [deploy/n8n/README.md](../deploy/n8n/README.md#operation) |

SSH (through the bastion): `ssh -i labsuser.pem -J ubuntu@<bastion> ubuntu@10.0.1.10` (qa) and `ubuntu@10.20.11.10` (production).
Pods: `sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-<environment> get pods`.

To save lab credit, stop the instances (or end the lab) after the session; the next deployment starts them. In
production the load balancer, its address and the disks keep costing while the instances are stopped.
