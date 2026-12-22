# infra/terraform

AWS Academy infrastructure (YAW-219, YAW-22). **Applied only by CI** (`deploy.yml`, see [docs/DEPLOYMENT.md](../../docs/DEPLOYMENT.md)), never from a
laptop; locally only `make tf-check` (no credentials, nothing is created).

| Path | Content |
|---|---|
| `modules/yawar-k8s` | VPC per environment: qa one public subnet; production public and private subnets in two zones with the bastion as NAT (YAW-228). Security groups, EC2 nodes, optional network load balancer. It owns no Elastic IP and no ECR repository: it finds the addresses of the persistent root by their `Name` tags and only associates them (node, load balancer zones and, with `bastion_elastic_ip`, the bastion) |
| `modules/rds` | RDS PostgreSQL 16 (YAW-103, ADR-050), off by default: two private data subnets, security group open only to the nodes, encrypted, automated backups, [README](modules/rds/README.md) |
| `modules/edge-api` | Amazon API Gateway HTTP API in front of the API Gateway (YAW-252, ADR-051), off by default: VPC Link to the NLB, JWT authorizer (Keycloak issuer and audience), throttling, access logs without secrets, [README](modules/edge-api/README.md) |
| `envs/qa-persistent`, `envs/production-persistent` | what survives `terraform destroy` of the environment (YAW-350), each with its own state key `yawar/<env>-persistent/terraform.tfstate`: the Elastic IPs (qa: the node; production: one per load balancer zone and the bastion) and the ECR repositories `yawar/*` with their lifecycle policy. `prevent_destroy` on both. Applied first by CI, never destroyed |
| `envs/qa` (account A) | the ephemeral root of qa: one `t3.large`, single-node Kubernetes |
| `envs/production` (account B) | the ephemeral root of production: three `t3.large` (one control plane, two workers), `t3.micro` bastion, network load balancer (TCP 80/443, PROXY protocol) on the workers |
| `bootstrap-state.sh` | creates the S3 state bucket `yawar-tfstate-<env>-<account>` if missing |
| `bootstrap-downloads.sh` | creates the private downloads bucket `yawar-<env>-downloads-<account>` if missing |
| `s3-bucket.sh` | shared by both: private, versioned, encrypted bucket with the AWS CLI |

## What each node installs (`modules/yawar-k8s/templates/node.sh.tftpl`)
Swap (4 GiB), containerd, Kubernetes 1.36 (kubeadm), the ECR credential provider (pulls with `LabInstanceProfile`),
Calico, a default storage class on the node disk, Helm, ingress-nginx on ports 80/443, cert-manager and the
ClusterIssuers `letsencrypt-prod` / `letsencrypt-staging`. The control plane creates `/var/lib/yawar/bootstrap.done`
when ready; log: `/var/log/yawar-bootstrap.log`.

## Variables
| Variable | |
|---|---|
| `admin_cidr` (required) | your public IP as `x.x.x.x/32`, the only address with SSH (in production, to the bastion) |
| `region` | `us-east-1` |
| `key_name` | `vockey`, the key pair of the lab |
| `downloads_bucket` (required) | name printed by `bootstrap-downloads.sh` |
| `public_host` | production: domain with a DNS A record to `public_ip` (GitHub variable `PUBLIC_HOST`); empty: `sslip.io` |
| `rds_enabled` | `false` (default): no RDS. `true`: the instance and its network; also `rds_instance_class`, `rds_multi_az` (production default `true`, set `false` if the lab refuses), `rds_backup_retention_days`, `rds_deletion_protection`, `rds_skip_final_snapshot`, `rds_logical_replication`, `rds_manage_master_user_password` |
| `edge_api_enabled` | `false` (default): no Edge API. `true`: VPC Link, HTTP API, stage and log group (production only: it needs the load balancer; qa fails the plan). Also `edge_keycloak_realm`, `edge_jwt_audience`, `edge_throttling_rate_limit`, `edge_throttling_burst_limit` (one budget for all clients), `edge_preflight_throttling_rate_limit`, `edge_preflight_throttling_burst_limit`, `edge_override_host_header` (default `true`), `edge_access_log_retention_days` (source IPs are personal data: keep it short) |
| `nightly_stop` | production: `false`; `true` creates the Lambda and EventBridge rule that stop the instances at 00:00 (Ecuador) |

## Run (by CI)
```bash
bucket=$(infra/terraform/bootstrap-state.sh qa)
# 1. the persistent root, importing what the account already has (.github/scripts/persistent-stack.sh imports qa)
terraform -chdir=infra/terraform/envs/qa-persistent init -backend-config="bucket=$bucket" -backend-config="region=us-east-1"
terraform -chdir=infra/terraform/envs/qa-persistent apply
# 2. the root of the environment, only once the persistent root has a state (persistent-stack.sh require-state)
terraform -chdir=infra/terraform/envs/qa init -backend-config="bucket=$bucket" -backend-config="region=us-east-1"
export TF_VAR_downloads_bucket=$(infra/terraform/bootstrap-downloads.sh qa)
TF_VAR_admin_cidr=<ip>/32 terraform -chdir=infra/terraform/envs/qa apply
```
Outputs: `public_ip`, `public_url` (`https://yawar-<env>-<ip>.sslip.io`), `control_plane_instance_id` (SSM),
`node_instance_ids`, `bastion_public_ip`, `ecr_registry`, `downloads_bucket`, and with `rds_enabled`: `rds_address`, `rds_port`, `rds_master_username`, `rds_master_user_secret_arn`, `rds_master_password_parameter`, and with `edge_api_enabled`: `edge_api_url`, `edge_api_access_log_group`.

## Behaviour to know
- Two states per environment (YAW-350, [docs/DEPLOYMENT.md](../../docs/DEPLOYMENT.md#persistent-stack)): `envs/<env>` can be
  destroyed between lab sessions; the addresses and the images belong to `envs/<env>-persistent`, which is never
  destroyed. The persistent root has two variables, `import_eip_allocation_ids` and `import_ecr_repositories`, that
  CI fills with what it finds in the account. `.github/scripts/test-terraform-stacks.sh` (part of `make tf-check`)
  fails if the ephemeral root declares an `aws_eip` or an `aws_ecr_repository`, or holds one in its state.
- No `aws_s3_bucket*` resources: the provider reads the Object Lock configuration, which AWS Academy denies
  (`s3:GetBucketObjectLockConfiguration`, explicit deny). Buckets are created by the scripts; `envs/*/removed.tf`
  makes older state forget the downloads bucket without deleting it.
- `apply` starts instances that the lab (or the nightly Lambda, when on) stopped. Stopped instances keep their disks
  and the Elastic IP (which costs a little while stopped).
- A changed bootstrap script or a newer Ubuntu image does not replace a running node (its disk holds the data). To
  rebuild one on purpose: `terraform apply -replace='module.cluster.aws_instance.node[0]'`, which deletes that data;
  rebuilding any production node means rebuilding the cluster (the join token lasts 24 hours).
- Turning `rds_enabled` off in qa deletes the instance and its data **without a final snapshot** (`rds_skip_final_snapshot` is true there): run `make db-backup DB_MODE=rds ENV=qa` first. Production keeps deletion protection and a final snapshot.
- RDS (when enabled) adds about 0.017 USD per hour for `db.t3.micro` (qa) and 0.034 for `db.t3.small` (production), doubled with Multi-AZ, plus 0.115 USD per GB-month of gp3 and backup storage above the instance size. Stop the instance at the end of a lab session (AWS restarts it after 7 days).
- The Edge API (when enabled) is billed per request (about 1 USD per million) plus CloudWatch Logs; the VPC Link has no hourly charge. Nothing to stop at the end of a session, but the lab only allows what ADR-051 lists: verify before the first apply.
- Cost estimate (list prices, us-east-1): qa about 0.09 USD per running hour. Production about 0.31 USD per hour
  (3 `t3.large` 0.25, bastion 0.01, load balancer 0.03, 5 public IPv4 addresses 0.025) plus 0.34 USD per day of
  disks: about 7.90 USD per day (240 per month) without the nightly stop, so the 50 USD credit of a lab account lasts
  about 6 days. With the instances stopped (end of a lab session) it still costs about 1.20 USD per day.
