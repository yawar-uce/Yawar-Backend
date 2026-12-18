# modules/rds

Amazon RDS for PostgreSQL 16 (ADR-050, YAW-103; the decision is YAW-23). Used by `envs/qa` and `envs/production`
behind `rds_enabled` (default `false`: nothing is created and the in-cluster PostgreSQL of the Helm chart stays).

| Resource | Notes |
|---|---|
| 2 data subnets + route table | One per zone, no internet route, no public address (RDS needs two zones even single-AZ). Ranges `10.x.21.0/24` and `10.x.22.0/24` |
| DB subnet group | The two data subnets |
| Security group | One ingress rule: TCP 5432 from the **security group of the Kubernetes nodes**. No CIDR rule, no egress |
| Parameter group | `name_prefix` and `create_before_destroy` (a major version upgrade needs a new group); `rds.force_ssl=1`; with `logical_replication`: `rds.logical_replication=1`, `max_slot_wal_keep_size`, slots and senders (T06) |
| Instance | `postgres` 16, gp3 20 GB, `storage_encrypted` (key `aws/rds`), `publicly_accessible = false`, automated backups (`backup_retention_period` at least 1), `deletion_protection` and final snapshot as variables (the snapshot is named `<name>-postgres-final-<random hex>`, unique so that an old one cannot block a destroy), `multi_az` as a variable, no enhanced monitoring (needs an IAM role) |

## Master password
- **Default** (`manage_master_user_password = true`): RDS creates and rotates it in AWS Secrets Manager. Terraform never
  sees it, so it is not in the state. The output `master_user_secret_arn` points to the secret (JSON `username` and
  `password`). The deployment, which runs on the control-plane node with `LabInstanceProfile`, reads it and creates the
  Kubernetes Secret `rds-master` (pods cannot read the instance credentials: the metadata hop limit is 1).
- **Fallback** (`false`, only if the lab refuses Secrets Manager): a `random_password` (in the encrypted state) stored in
  the SSM SecureString `/yawar/<environment>/rds/master-password`; the output `master_password_parameter` names it.

## One database and one role per service
Not created by Terraform. A provider that creates roles (`postgresql`) must reach the private endpoint from the CI
runner, which cannot, and would put every service password in the state. Instead a Helm Job inside the cluster
(`deploy/helm/yawar`, hook `pre-install,pre-upgrade`) connects with the `rds-master` Secret and creates, idempotently,
the database and the owner role of each service (`donors_db`, `appointments_db`, `keycloak`, `n8n`, later the others)
with the passwords that `create-secrets.sh` already generated in `postgres-secrets`. Terraform only outputs where to
connect.

## Outputs
`address`, `port`, `identifier`, `master_username`, `master_user_secret_arn`, `master_password_parameter`,
`security_group_id`, `subnet_ids`, and the settings that the env root tests assert: `multi_az`, `deletion_protection`,
`skip_final_snapshot`, `final_snapshot_identifier`, `backup_retention_period`, `engine_major_version`. The env roots
republish the connection ones as `rds_*`.

## Availability, recovery and turning it off
- `multi_az` defaults to false in the module; the production root sets true and QA false, both overridable
  (`rds_multi_az`): AWS Academy may refuse Multi-AZ. Multi-AZ changes availability and the recovery time (failover
  instead of a restore into a new instance), not the RPO.
- RPO: automated backups ship the transaction log about every 5 minutes, so a point-in-time restore loses about 5
  minutes at most, inside `backup_retention_period` (ADR-050).
- **Turning `rds_enabled` off in QA deletes the instance and its data with no final snapshot** (QA has
  `skip_final_snapshot = true` and no deletion protection): `make db-backup DB_MODE=rds ENV=qa` first. Production has
  deletion protection and a final snapshot; remove the protection in one apply, destroy in the next.

## Test
`terraform -chdir=infra/terraform/modules/rds init -backend=false && terraform -chdir=... test` (mocked provider, no
credentials): security group only from the nodes and no egress rules, encryption, no public access, backups, `multi_az`,
the outputs of the safety settings, both password modes, final snapshot and the lab size limit.

## Restore from RDS backups
Automated backups give point-in-time recovery inside the retention window. A restore always makes a **new** instance;
nothing is overwritten. Not run from this repository (it needs the lab account):
```bash
aws rds restore-db-instance-to-point-in-time \
  --source-db-instance-identifier yawar-<env>-postgres --target-db-instance-identifier yawar-<env>-postgres-restored \
  --use-latest-restorable-time --db-subnet-group-name yawar-<env>-postgres \
  --vpc-security-group-ids <security_group_id output> --no-publicly-accessible --no-multi-az
```
Then either point the chart at it for a while (`global.database.host`) and check the data, or copy what you need with
`make db-backup` / `make db-restore DB_MODE=rds` (deploy/helm/yawar/README.md). Delete the restored instance afterwards:
it costs instance hours.

## Shutdown
RDS is not stopped by the lab. At the end of a session stop it (`aws rds stop-db-instance`; AWS restarts it by itself
after 7 days, check between sessions). Terraform apply does not start it again: `aws rds start-db-instance`.
