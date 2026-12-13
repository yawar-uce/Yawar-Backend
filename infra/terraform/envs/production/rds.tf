# Amazon RDS for PostgreSQL (ADR-050, YAW-103). Off by default: with rds_enabled = false nothing here exists and the
# in-cluster PostgreSQL of the Helm chart stays the database. Every size and safety setting is a variable.
variable "rds_enabled" {
  type        = bool
  default     = false
  description = "Create the RDS PostgreSQL instance, its two private data subnets and its security group."
}

variable "rds_instance_class" {
  type        = string
  default     = "db.t3.small"
  description = "RDS instance class; AWS Academy allows up to medium."
}

variable "rds_allocated_storage_gb" {
  type    = number
  default = 20
}

variable "rds_multi_az" {
  type        = bool
  default     = true
  description = "Multi-AZ standby (default in production); the lab may refuse it: set false then. It changes availability and recovery time, not the RPO (about 5 minutes with automated backups and point-in-time recovery, ADR-050)."
}

variable "rds_backup_retention_days" {
  type        = number
  default     = 7
  description = "Automated backups and point-in-time recovery, in days."
}

variable "rds_deletion_protection" {
  type    = bool
  default = true
}

variable "rds_skip_final_snapshot" {
  type    = bool
  default = false
}

variable "rds_logical_replication" {
  type        = bool
  default     = false
  description = "rds.logical_replication=1 for Debezium (T06); needs a reboot of the instance."
}

variable "rds_manage_master_user_password" {
  type        = bool
  default     = true
  description = "true: RDS keeps the master password in Secrets Manager (not in the state). false: fallback in SSM."
}

module "rds" {
  count  = var.rds_enabled ? 1 : 0
  source = "../../modules/rds"

  name                    = "yawar-production"
  environment             = "production"
  vpc_id                  = module.cluster.vpc_id
  subnet_cidrs            = [cidrsubnet(module.cluster.vpc_cidr, 8, 21), cidrsubnet(module.cluster.vpc_cidr, 8, 22)]
  nodes_security_group_id = module.cluster.nodes_security_group_id

  instance_class              = var.rds_instance_class
  allocated_storage_gb        = var.rds_allocated_storage_gb
  multi_az                    = var.rds_multi_az
  backup_retention_period     = var.rds_backup_retention_days
  deletion_protection         = var.rds_deletion_protection
  skip_final_snapshot         = var.rds_skip_final_snapshot
  logical_replication         = var.rds_logical_replication
  manage_master_user_password = var.rds_manage_master_user_password
}
