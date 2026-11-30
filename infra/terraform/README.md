# infra/terraform

AWS Academy infrastructure (YAW-219, YAW-22). **Applied only by CI** (`deploy.yml`, see [docs/DEPLOYMENT.md](../../docs/DEPLOYMENT.md)), never from a
laptop; locally only `make tf-check` (no credentials, nothing is created).

| Path | Content |
|---|---|
| `modules/yawar-k8s` | VPC with one public subnet, security groups, EC2 nodes, Elastic IP, ECR repositories `yawar/*` |
| `envs/qa` (account A) | one `t3.large`: single-node Kubernetes |
| `envs/production` (account B) | three `t3.large` (one control plane, two workers), `t3.micro` bastion, Lambda that stops them every night |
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

## Run (by CI)
```bash
bucket=$(infra/terraform/bootstrap-state.sh qa)
terraform -chdir=infra/terraform/envs/qa init -backend-config="bucket=$bucket" -backend-config="region=us-east-1"
export TF_VAR_downloads_bucket=$(infra/terraform/bootstrap-downloads.sh qa)
TF_VAR_admin_cidr=<ip>/32 terraform -chdir=infra/terraform/envs/qa apply
```
Outputs: `public_ip`, `public_url` (`https://yawar-<env>-<ip>.sslip.io`), `control_plane_instance_id` (SSM),
`node_instance_ids`, `bastion_public_ip`, `ecr_registry`, `downloads_bucket`.

## Behaviour to know
- No `aws_s3_bucket*` resources: the provider reads the Object Lock configuration, which AWS Academy denies
  (`s3:GetBucketObjectLockConfiguration`, explicit deny). Buckets are created by the scripts; `envs/*/removed.tf`
  makes older state forget the downloads bucket without deleting it.
- `apply` starts instances that the lab or the nightly Lambda stopped. Stopped instances keep their disks and the
  Elastic IP (which costs a little while stopped).
- A changed bootstrap script or a newer Ubuntu image does not replace a running node (its disk holds the data). To
  rebuild one on purpose: `terraform apply -replace='module.cluster.aws_instance.node[0]'`, which deletes that data;
  rebuilding any production node means rebuilding the cluster (the join token lasts 24 hours).
- Cost per running hour (list prices): qa about 0.09 USD, production about 0.27 USD.
