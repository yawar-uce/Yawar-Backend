# Deployment

Merging into `qa` or `production` deploys that environment from GitHub Actions
([deploy.yml](../.github/workflows/deploy.yml)). Nothing is applied from a laptop.

| | qa | production |
|---|---|---|
| AWS Academy account | A | B |
| Nodes | one `t3.large` for the platform, one node per microservice + bastion (SSH only) | three `t3.large` for the platform, one node per microservice + bastion, no nightly stop |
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
| `IMPORT_EIP_ALLOCATION_IDS`, `IMPORT_ECR_REPOSITORIES` | variables | both (normally unset) | override of what the deployment finds by itself for the [persistent stack](#persistent-stack), as JSON: `{"public-0":"eipalloc-…"}` and `["ms-donors","web"]` |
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

## Stable secrets
An environment is destroyed and recreated between lab sessions, and its cluster generates its passwords. Four secrets
must come back the same, because data that is restored or lives outside the cluster depends on them (YAW-355):

| SSM SecureString | Kubernetes Secret | Why it must not change |
|---|---|---|
| `/yawar/<env>/secrets/samba-ad-secrets` (JSON: `AD_ADMIN_PASSWORD`, `SVC_KEYCLOAK`, `passwords.env`) | `samba-ad-secrets` | Keycloak binds to the directory with `SVC_KEYCLOAK`; the ten staff users keep their passwords |
| `/yawar/<env>/secrets/MQTT_SENSOR_PASSWORD` | `mosquitto-secrets` | the simulator on the PC connects with it |
| `/yawar/<env>/secrets/MQTT_INGESTOR_PASSWORD` | `mosquitto-secrets`, `ms-cold-chain-secrets` | account of ms-cold-chain on the broker |
| `/yawar/<env>/secrets/N8N_ENCRYPTION_KEY` | `n8n-secrets` | n8n cannot read its stored credentials with another key |

At every deployment the node resolves each one in this order
([create-secrets.sh](../deploy/helm/yawar/create-secrets.sh), `SECRETS_STORE=ssm`): the Kubernetes Secret if it exists;
otherwise the SSM parameter; otherwise it is generated and stored in SSM. So there is nothing to run by hand:

- an environment that already runs copies its four values to SSM at its **next deployment** (the log says
  `kept from the cluster, copied to SSM`). **Deploy once before the first destroy**, or they are lost with the cluster;
- a recreated environment reads them (`read from SSM`);
- if the cluster and SSM differ, the cluster is kept and SSM follows it; the run shows a warning that names the secret
  (never its value), also in the job summary, and the previous value stays in the history of the parameter
  (`aws ssm get-parameter-history`).

If SSM cannot be read, or a new value cannot be stored, the deployment stops before any Secret is created: a failed
read is never taken as "no parameter". If the node can read but not write, see [First deployment](#first-deployment). Values are never printed. Every other password is generated again with the cluster.
`DONORS_BLOOD_TYPE_KEY` is not in SSM: it stays in the GitHub environment ([Blood type key](#blood-type-key)). kind and
the local stack do not use SSM.

The parameters belong to the AWS account, so they outlive `terraform destroy` (Terraform does not manage them) but not
a [change of AWS account](#change-of-aws-account). To read one on purpose:
`aws ssm get-parameter --with-decryption --name /yawar/qa/secrets/MQTT_SENSOR_PASSWORD --query Parameter.Value --output text`.

**After a restore**, the Keycloak database is the realm of the backup, with the bind password and the client secrets
it had. `make db-restore` runs the Job `keycloak-config` again once Keycloak is back, so the realm takes the ones of the
cluster; it fails if that import fails (`kubectl -n yawar-<env> logs job/keycloak-config`) and is safe to run again. The
directory itself is not in the backup: it is created again from `deploy/ad/users.csv` with the stored passwords.

## Database backup
With the lab of the environment running, from WSL or Linux:

```bash
make aws-secrets ENV=qa DEPLOY=0     # fresh credentials (it also reads them from ~/.aws)
make db-backup ENV=qa                # asks for a passphrase twice (or set BACKUP_PASSPHRASE)
```
It saves `backups/<env>-<UTC time>.tar.gpg` and its `.sha256` (ignored by git). The node dumps every database of the
environment's PostgreSQL, the cold-chain database of TimescaleDB, the n8n workflows and the Keycloak administrator
password, and encrypts them with the passphrase (gpg, AES-256) before they leave; the file crosses the private
downloads bucket and is deleted from it.

**Cold chain (YAW-357).** Where the cold chain runs, `coldchain_db` is dumped whole with `pg_dump -Fc`, as TimescaleDB
documents: hypertables, chunks, compressed data, continuous aggregates and the catalog of the extension. ms-cold-chain
keeps running; the dump and the row counts are taken in one snapshot, and a hypertable counts as one table. The restore
stops ms-cold-chain, recreates the database and runs `timescaledb_pre_restore()`, `pg_restore` and
`timescaledb_post_restore()`, then compares the row counts. TimescaleDB restores a dump only into **the same version**
of the extension: the backup records it (the log says `database coldchain_db (TimescaleDB <version>)`), and a restore
into another version stops before anything changes and names both. The version is pinned exactly
(`timescaledb.image: timescale/timescaledb:<x.y.z>-pg16` in `values.yaml`, the same tag in `deploy/local/compose.yaml`
and in the integration tests of ms-cold-chain; `test-db-backup.sh` fails if they differ or the tag can move).

**Upgrading TimescaleDB**, in this order, so that there is always a backup that the running version can restore:

1. If the environment was destroyed, deploy the commit that still has the **old** image and restore the latest backup
   on it (`make db-restore`). Never restore an old backup on the new image.
2. Change the image tag (chart, compose and the three integration tests) and deploy. The data volume is kept, and the
   new image only brings the new library: the database still runs the old version of the extension.
3. Upgrade the extension, as the first command of a new session:
   `kubectl -n yawar-<env> exec -it timescaledb-0 -- psql -X -U postgres -d coldchain_db -c 'ALTER EXTENSION timescaledb UPDATE;'`
   and check it with `-c '\dx timescaledb'`.
4. Take a new backup at once (`make db-backup`): its log must name the new version. From here on the older backups
   restore only with the old image.

**TLS certificate (YAW-358).** The backup holds the Secret of the certificate of the public host (`yawar-tls`, the one
the Ingress names), with its labels and annotations untouched: cert-manager compares the issuer annotations with the
Certificate, and issues again when they differ. A recreated environment that gets the Secret back **before the chart is
installed** makes its Certificate ready with it and asks Let's Encrypt for nothing, which matters because Let's Encrypt
limits how many certificates a host gets per week. `make kind-tls-test` proves it with a real cert-manager.

- Alone, before the chart: `make db-restore ENV=qa FILE=backups/<file> ONLY=tls PUBLIC_URL=https://<host>`. It touches no
  database, stops nothing and creates the namespace if it is missing. The deployment with `data: backup` runs this
  step by itself (YAW-361).
- The full restore also puts it back, before any service is stopped, taking the host from the Ingress.
- It is restored only if it is for the same host and has more than 15 days left. Otherwise the log says why
  (`not for the host …`, `15 days or less left`, `the public host is not known`, `no certificate in this backup`) and
  cert-manager requests a new one, as it would have done anyway: it is never an error.
- A certificate of the cluster that is still good is kept; one that is about to expire is replaced by a good one of
  the backup.

The host stays the same across recreations because the Elastic IP does ([Persistent stack](#persistent-stack)); with
another IP and no custom domain the `sslip.io` host changes and the certificate is skipped.

**Directory (YAW-359).** The backup holds the data volume of Samba AD: every staff account with its object id, password
and groups. Keycloak knows a staff account by that object id (`uuidLDAPAttribute: objectGUID`), so a recreated
environment needs the same directory, not a new one with the same user names.

- **Backup.** Samba AD is stopped while its volume is copied (a consistent database) and started again: about a minute
  in which staff cannot sign in; donors are not affected. A short-lived Pod (`yawar-ad-tools`, the image of Samba AD)
  reads the volume. The log says `directory: <n> accounts saved`. If the copy fails there is no backup and Samba AD is
  started again.
- **Restore.** The volume is replaced while Keycloak is stopped, after the databases, so Keycloak starts on the accounts
  its restored database knows. The restore then checks that the accounts are the ones the backup lists
  (`directory restored: <n> accounts (ids match)`). If the copy cannot be put back or the accounts differ, the directory
  and the stopped services stay stopped; running the restore again is safe.
- **Bind account.** The directory of the backup holds the password `svc.keycloak` had then. If the Secret of this
  cluster (`samba-ad-secrets`/`SVC_KEYCLOAK`, a [stable secret](#stable-secrets)) says another one, the restore sets the
  account to the one of the cluster; the people keep the passwords of the backup.
- **LDAPS trust.** The certificate and the CA of the directory are not in its volume and not in the backup: they are the
  Secret `samba-ad-tls`, which the chart generates on the first install, mounts into Samba AD (over `tls/`) and into
  Keycloak (`KC_TRUSTSTORE_PATHS`). A recreated environment gets a new CA and both sides use it, so Keycloak trusts the
  restored directory with no manual step.
- **A backup without the directory** (made before this change) leaves the directory alone. The restore compares the
  staff ids that the Keycloak of the backup holds (`LDAP_ID`) with the accounts of the directory, before anything changes:
  - they are there (the environment the backup was taken from): it restores and no account changes;
  - they are not (the environment was created again): it **stops, with nothing changed**. Keycloak would hold accounts
    it cannot match, fail to list its users, and the realm could not be applied. The two options: restore a backup that
    holds the directory, or run it again with `make db-restore ... RESET_STAFF_ACCOUNTS=1`, which removes the staff
    accounts imported from the old directory from Keycloak before the realm is applied and says how many. They are
    created again at their next sign-in, with new Keycloak ids, so what refers to the old ids no longer matches them.
  Without `RESET_STAFF_ACCOUNTS=1` nothing is ever removed from Keycloak.
- **The helper Pod** gets the node selector, tolerations, affinity and pull secrets of Samba AD, so it runs where the
  volume is. If it is not running after 5 minutes (`AD_TOOLS_TIMEOUT`) the backup fails, says what the cluster reports
  and starts Samba AD again: the directory never stays stopped because the copy could not start.
- **Seed data** (`data: seed`, YAW-361): no restore runs, so the directory is created fresh, as today.

`make ad-backup-test` proves it with a real Samba AD and a real Keycloak in Docker: after the copy, the destruction of
the environment and the restore into a new one with another CA, a staff user has the same object id, groups and
password, the same Keycloak user id and roles, and Keycloak binds over LDAPS.

A dump that fails (any database of PostgreSQL, or the cold chain) fails the whole backup: it says which database,
uploads nothing and leaves no partial object in the bucket. A backup without
the cold-chain database (made before this, or where the cold chain does not run) still restores and leaves
`coldchain_db` as it is; a backup with it is refused, before anything changes, where there is no TimescaleDB.
Keep the passphrase and the file: **without the passphrase the backup cannot be read**, and the blood types inside it
also need `DONORS_BLOOD_TYPE_KEY` of the environment.

### Backups kept in the bucket (YAW-360)

The shutdown of an environment needs a backup that nobody types a passphrase for and nobody downloads:

```bash
gh secret set BACKUP_PASSPHRASE --env qa --repo yawar-uce/Yawar-Backend   # once per environment; asked, never shown
BACKUP_PASSPHRASE=... make db-backup ENV=qa STORE=bucket                  # what the workflow runs
make db-restore ENV=qa FILE=latest                                        # the latest one of the bucket
```

- **Where.** The private downloads bucket of the account (`yawar-<env>-downloads-<account>`, made by
  `bootstrap-downloads.sh`, not by Terraform: `terraform destroy` does not touch it), as
  `backups/<env>/<env>-<UTC time>.tar.gpg` with `<name>.sha256` next to it. Encrypted on the node, as always.
- **Passphrase.** The GitHub environment secret `BACKUP_PASSPHRASE` (at least 12 characters). Keep a copy outside
  GitHub: a secret cannot be read back, and without it no kept backup can be opened. With `STORE=bucket` nothing is
  asked; without the variable it stops.
- **Verified before it counts.** The object is read back from the bucket and its SHA-256 compared with the one the node
  computed. If they differ, or it cannot be read, it is removed and the command fails.
- **The latest 5** (`BACKUP_KEEP`). Older ones are removed only after the new one is in the bucket and verified, never
  before; a backup that fails removes nothing. Only objects named like a backup of that environment are counted or
  removed.
- **`FILE=latest`** takes the backup with the latest UTC time in its name (not the last one uploaded). The node checks
  its SHA-256 before opening it and stops, with nothing changed, if it does not match or there is no `.sha256`. The
  backup stays in the bucket. Exit status 3 means that the bucket holds no backup of the environment.
- **`make db-backup ENV=qa`** without `STORE` works as before: typed passphrase, file in `backups/` on the PC, nothing
  left in the bucket. Use it before a change of AWS account: the bucket belongs to the account and is lost with it.

## Change of AWS account
Everything that must survive: the databases (a backup) and `DONORS_BLOOD_TYPE_KEY` (already in the GitHub
environment, see [Blood type key](#blood-type-key)). Run it from WSL or Linux, example for qa:

1. **Old account, lab running:** `make db-backup ENV=qa`. Keep the file, its `.sha256` and the passphrase.
2. **New account:** copy its lab credentials to `~/.aws/credentials`, then `make aws-secrets ENV=qa`: it stores them
   in GitHub and deploys an empty environment with the same key. Wait until the deployment succeeds.
3. `make db-restore ENV=qa FILE=backups/qa-<time>.tar.gpg` and type `qa` to confirm. It stops `ms-donors`,
   `ms-cold-chain` and Keycloak, replaces the databases, checks the row counts, starts them, applies the realm again with the Secrets of
   the new cluster and reports whether the key reads the stored blood types.
4. Deploy again so Keycloak gets the new addresses: `gh workflow run deploy.yml --ref qa`.
5. With a custom domain, point its DNS records to the new IPs (they are in the job summary); `PUBLIC_HOST` stays.
6. Check: sign in as a donor that had a blood type and open the profile; the value is the same.

What does not move: the [stable secrets](#stable-secrets) (SSM belongs to the account: the new environment generates
new ones, so Active Directory users are recreated and staff sign in with the new passwords, the simulator needs the new
MQTT password, and n8n credentials are entered again), n8n execution history, logs and metrics, and messages waiting in RabbitMQ (the unsent ones of the outbox
are in the database and are sent again).

## Persistent stack
Each environment has two Terraform states in its state bucket (YAW-350), so that the environment can be destroyed
between lab sessions without losing its addresses or its images:

| Root | State key | Owns | Destroyed between sessions |
|---|---|---|---|
| `infra/terraform/envs/<env>-persistent` | `yawar/<env>-persistent/terraform.tfstate` | the Elastic IPs (qa: the node; production: one per load balancer zone and the bastion) and the ECR repositories `yawar/*` with their lifecycle policy | **never**: they refuse it (`prevent_destroy`) |
| `infra/terraform/envs/<env>` | `yawar/<env>/terraform.tfstate` | everything else: network, instances, load balancer, RDS, Edge API. It finds the Elastic IPs by their `Name` tags and only associates them | yes |

Every deployment applies the persistent root first. Before that it looks up what the account already has, the
Elastic IPs by `Name` tag (`yawar-<env>`, `yawar-production-nlb-1`, `yawar-production-bastion`) and the repositories
by name, and imports it, so nothing is created twice; what is missing is created. No allocation id is typed by hand.
The root of the environment is not applied while the persistent root has no state.

**Promotion rule:** YAW-351, YAW-352, YAW-353 and YAW-354 are merged to `dev` one by one, but they reach `qa` and
`production` **together, in one promotion**. Only YAW-354 makes the pipeline apply the persistent root; the earlier
ones alone would make the environment root forget resources that no state owns yet.

### One-time migration
The first deployment with these changes moves the resources from one state to the other. Nothing is released,
deleted or recreated: the persistent root imports them and the environment root forgets them (`removed` blocks with
`destroy = false`). **Order: qa first, verify, and only then production.** qa is the rehearsal.

**Stop condition.** A deployment must not go on if the plan of the persistent root shows any resource to destroy,
or if the plan of the environment root shows a creation, a change or a destruction of an `aws_eip`, an
`aws_ecr_repository` or an `aws_ecr_lifecycle_policy` (forgetting them, *will no longer be managed*, is the
migration). The pipeline enforces it: each root is planned to a file, the plan is checked
(`persistent-stack.sh check-plan`) and only that plan is applied, so a refused plan changes nothing. The run then
fails with `The plan of the persistent root would destroy …` or `The plan of the root of the environment would change
resources it must not own …`, naming them. **Do not work around that error** (no manual apply, no `-target`): read
[If the migration fails](#if-the-migration-fails). The approval of the `production` environment is given before the
job starts, so it cannot depend on the plan: this check is what stops the run.

Before each environment, with the lab credentials of its account, write down what exists (read-only):

```bash
aws ec2 describe-addresses --filters "Name=tag:Project,Values=yawar" --output text \
  --query 'Addresses[].[Tags[?Key==`Name`]|[0].Value,AllocationId,PublicIp,AssociationId]'
aws ecr describe-repositories --query 'repositories[].repositoryName' --output text
aws ecr describe-images --repository-name yawar/ms-donors --query 'length(imageDetails)'
```

**qa**
1. `make aws-secrets ENV=qa DEPLOY=0`, then merge the promotion `dev → qa` that carries the four tasks.
2. In the run, the step *Apply the persistent stack* prints the import variables it found: the allocation id written
   down and every repository. It must end with `Apply complete! Resources: 12 imported, 11 added, … 0 destroyed`
   (the address and the 11 repositories imported; the 11 lifecycle policies are written again with the same rules).
3. The step *Apply the infrastructure* must list the address and the repositories as *will no longer be managed by
   Terraform, but will not be destroyed*, and end with **`0 destroyed`**.
4. Verify: the *Public IP* of the job summary is the address written down; the first command above gives the same
   allocation id; the image count is the same; `curl -sS -o /dev/null -w '%{http_code}\n' https://<qa host>/` answers
   `200`.
5. Run the deployment once more (`make aws-secrets ENV=qa`): both applies must change nothing of these resources.

**production**, only after qa is verified, and **outside a demo**: the first apply gives the bastion its Elastic IP,
so **its public address changes once**. The bastion is the NAT of the private nodes: their outbound traffic (image
pulls, SSM, the certificate renewals) is cut for a few seconds while the address is swapped, and SSH goes to the new
address from then on. The public URL does not change: it uses the addresses of the load balancer.

1. `make aws-secrets ENV=production DEPLOY=0`, then merge the promotion `qa → production`.
2. Check the same two steps as in qa: 13 imported (two addresses and the 11 repositories) and the address of the
   bastion among the added ones; in the infrastructure step the only addition is the association of that address
   with the bastion, and still `0 destroyed`.
3. Verify right after the run:

   ```bash
   # SSM reachability: every node answers Online (they reach SSM through the bastion)
   aws ssm describe-instance-information --output text \
     --query 'InstanceInformationList[].[InstanceId,PingStatus]'
   # outbound access from a private node: it must print the new address of the bastion
   aws ec2 describe-addresses --filters "Name=tag:Name,Values=yawar-production-bastion" \
     --query 'Addresses[0].PublicIp' --output text
   id=$(aws ssm send-command --instance-ids <control plane instance id> --document-name AWS-RunShellScript \
     --parameters 'commands=["curl -sS --max-time 10 https://checkip.amazonaws.com"]' --query Command.CommandId --output text)
   aws ssm get-command-invocation --command-id "$id" --instance-id <control plane instance id> \
     --query StandardOutputContent --output text
   # the public URL still answers, on the same addresses as before
   curl -sS -o /dev/null -w '%{http_code}\n' https://<production host>/
   ```
   The control plane instance id is in the log of the step *Apply the infrastructure*
   (`control_plane_instance_id`). Use the new bastion address in your SSH command.

### If the migration fails
Every way out below is a re-run, an import or a `terraform state rm` (which only makes a state forget). **Never** run
`terraform destroy` in a persistent root, `aws ec2 release-address` or `aws ecr delete-repository`: those are the
only commands that lose an address or the images.

| # | Where it stopped | Persistent root | Environment root | Do |
|---|---|---|---|---|
| 1 | the lookup: two addresses with one `Name` tag | unchanged | unchanged | see which one is in use (it has an `AssociationId`, or it is the one the DNS points to) and remove the tag from the other, which stays allocated: `aws ec2 delete-tags --resources <eipalloc of the unused one> --tags Key=Name`. Re-run |
| 2 | *Apply the persistent stack*, half way (expired credentials, an import error) | owns part of the resources | still owns all of them | re-run the deployment: what is already imported is skipped. Both states naming the same resource is harmless: neither destroys it |
| 3 | the check of the persistent state | has no state | unchanged | re-run the whole deployment, not only the failed step |
| 4 | *Apply the infrastructure*, half way | owns everything | forgot some or all of them; in production the bastion may or may not have its address yet | re-run. If Terraform says `no matching EIP found` or `multiple EIPs matched`, compare the `Name` tags with the table above (first command of [One-time migration](#one-time-migration)) and fix the tags, never the addresses |
| 5 | `The plan of … would destroy …` or `… would change resources it must not own …` (the stop condition) | unchanged by this run | unchanged by this run | nothing was applied. A resource is in a state whose code no longer declares it, or a `removed` block is missing: compare the branch with `dev` (all of YAW-351 to YAW-354 must be there) and re-run. Never apply by hand to get past it |
| 6 | you want the previous code back | owns everything | forgot everything | give the resources back to the previous owner **before** deploying the previous code, as below. Deploying it first would create new addresses |

Returning the resources to the environment root (row 6). This is the only time Terraform runs from a laptop; lab
credentials of the account, example for qa:

```bash
env=qa
account=$(aws sts get-caller-identity --query Account --output text)
bucket=yawar-tfstate-$env-$account
export TF_VAR_admin_cidr=<your ip>/32 TF_VAR_downloads_bucket=yawar-$env-downloads-$account

# 1. From a checkout of the commit BEFORE the migration: the environment root adopts them again.
old() { terraform -chdir=infra/terraform/envs/$env "$@"; }
old init -input=false -backend-config="bucket=$bucket" -backend-config="region=us-east-1"
old import 'module.cluster.aws_eip.this' <eipalloc of the Name tag yawar-$env>
# production only: old import 'module.cluster.aws_eip.lb_extra[0]' <eipalloc of yawar-production-nlb-1>
for r in config-server discovery-service api-gateway ms-donors ms-appointments ms-inventory ms-distribution \
  ms-cold-chain coldchain-simulator samba-ad web; do
  old import "module.cluster.aws_ecr_repository.this[\"$r\"]" "yawar/$r"
  old import "module.cluster.aws_ecr_lifecycle_policy.this[\"$r\"]" "yawar/$r"
done
# production only, so that the bastion keeps its new address instead of losing it:
#   old state rm 'module.cluster.aws_eip_association.bastion[0]'
old plan    # must add or destroy no aws_eip and no aws_ecr_repository

# 2. From a checkout WITH the migration: the persistent root forgets them (nothing is deleted).
new() { terraform -chdir=infra/terraform/envs/$env-persistent "$@"; }
new init -input=false -backend-config="bucket=$bucket" -backend-config="region=us-east-1"
new state rm aws_eip.this aws_ecr_repository.this aws_ecr_lifecycle_policy.this
```
Then revert the promotion in the branch and let it deploy. In production the Elastic IP of the bastion stays
allocated and associated, owned by no state; the next migration finds it by its tag and imports it.

## What the workflow does
1. Checks the settings and credentials, and waits for `ci` of the commit to succeed.
2. production: finds the successful qa run with the same files and downloads its images.
3. Creates the Terraform state and downloads buckets if missing. Applies the [persistent stack](#persistent-stack)
   `infra/terraform/envs/<environment>-persistent` (Elastic IPs, ECR repositories), importing what already exists, and
   then `infra/terraform/envs/<environment>`, which only uses those addresses; this also starts stopped instances.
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
- The ECR repositories are created by step 3 (the persistent stack; from then on they stay), so the `publish` job of Yawar-Frontend fails before it. Merge the
  frontend promotion too, and when the backend run is waiting for the web image (15 minutes), re-run the frontend job.
  If the wait ran out, re-run the backend run afterwards.
- A new node needs about 10 minutes to install Kubernetes.
- **Stable secrets, first qa deployment with YAW-355.** The node writes the four [stable secrets](#stable-secrets) to
  SSM with its instance role (`LabInstanceProfile`), the one that already writes the parameters of the deployment. In the
  log of *Deploy with Helm on the node* each of the four names must say `copied to SSM` (an environment that already
  runs), `read from SSM` or `generated and stored in SSM`. If that role cannot write parameters, the log shows
  `An error occurred (AccessDeniedException) when calling the PutParameter operation` and then one of:

  | What the run shows | What it means | Do |
  |---|---|---|
  | warning `Stable secret <name> of qa is only in the cluster: it could not be copied to SSM`, four times, also in the job summary; the deployment succeeds | the environment already runs and keeps working, but its four secrets are not in SSM | **do not destroy the environment.** The runner cannot read the values of the cluster, so they can only be kept by fixing the role (lab policy), or accepted as lost: then run the fallback below before the next recreation and expect new staff passwords, a new MQTT password and n8n credentials to enter again |
  | the step fails with `stable secret <name>: the new value could not be stored in SSM` | a new environment has nowhere to keep its secrets; no Secret was created | the fallback below, then re-run the deployment |

  **Fallback: the runner writes them.** From WSL, with the lab credentials of that account in `~/.aws` (the ones of
  `make aws-secrets`): `AWS_PROFILE=default AWS_REGION=us-east-1 deploy/helm/yawar/create-secrets.sh qa --ssm-only`. It
  generates the parameters that are missing, prints no value, needs no cluster and changes nothing that already exists;
  the node then only reads them. Check with
  `aws ssm get-parameters-by-path --path /yawar/qa/secrets --query 'Parameters[].Name'` (four names).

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
| `The plan of … would destroy …`, `… would change resources it must not own …` | the stop condition of the [persistent stack](#persistent-stack); nothing was applied: [If the migration fails](#if-the-migration-fails), row 5 |
| `Elastic IPs carry the Name tag …` | two addresses have the tag of the environment; nothing was applied: [If the migration fails](#if-the-migration-fails), row 1 |
| `The persistent Terraform root of … has no state` | nothing was applied: re-run the whole deployment, so that the step *Apply the persistent stack* runs first |
| `no matching EIP found` or `multiple EIPs matched` (Terraform) | the Name tags of the addresses changed: [If the migration fails](#if-the-migration-fails), row 4 |
| `donor notifications: ms-donors still has … events to publish` | n8n is stopped: check `ms-donors` and RabbitMQ, then re-run the deployment |
| `donor notifications:` or `n8n check failed` | the message names what is wrong; logs: [deploy/n8n/README.md](../deploy/n8n/README.md#operation) |

SSH (through the bastion): `ssh -i labsuser.pem -J ubuntu@<bastion> ubuntu@10.0.1.10` (qa) and `ubuntu@10.20.11.10` (production).
Pods: `sudo kubectl --kubeconfig /etc/kubernetes/admin.conf -n yawar-<environment> get pods`.

To save lab credit, stop the instances (or end the lab) after the session; the next deployment starts them. In
production the load balancer, its address and the disks keep costing while the instances are stopped.
