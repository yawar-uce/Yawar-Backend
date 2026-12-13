variable "name" {
  type        = string
  description = "Prefix of every resource, e.g. yawar-qa."
}

variable "environment" {
  type        = string
  description = "qa or production: part of the SSM parameter path of the fallback master password."
  validation {
    condition     = contains(["qa", "production"], var.environment)
    error_message = "environment is qa or production."
  }
}

variable "vpc_id" {
  type        = string
  description = "VPC of the Kubernetes cluster (output vpc_id of the yawar-k8s module)."
}

variable "subnet_cidrs" {
  type        = list(string)
  description = "Two ranges of the VPC for the private data subnets, one per zone (RDS needs two zones even if single-AZ)."
  validation {
    condition     = length(var.subnet_cidrs) == 2 && alltrue([for c in var.subnet_cidrs : can(cidrhost(c, 0))])
    error_message = "subnet_cidrs is a list of exactly two CIDR ranges."
  }
}

variable "nodes_security_group_id" {
  type        = string
  description = "Security group of the Kubernetes nodes: the only source allowed to reach PostgreSQL."
}

variable "engine_major_version" {
  type        = string
  default     = "16"
  description = "PostgreSQL major version; RDS picks the minor version and upgrades it."
}

variable "instance_class" {
  type        = string
  default     = "db.t3.micro"
  description = "AWS Academy allows RDS instances up to medium."
  validation {
    condition     = can(regex("^db\\.[a-z0-9]+\\.(micro|small|medium)$", var.instance_class))
    error_message = "AWS Academy allows RDS instance classes up to medium, e.g. db.t3.micro, db.t3.small, db.t3.medium."
  }
}

variable "allocated_storage_gb" {
  type        = number
  default     = 20
  description = "gp3 storage. Encrypted with the AWS managed key aws/rds."
  validation {
    condition     = var.allocated_storage_gb >= 20 && var.allocated_storage_gb <= 100
    error_message = "allocated_storage_gb is between 20 (the gp3 minimum) and 100 (lab disk quota)."
  }
}

variable "multi_az" {
  type        = bool
  default     = false
  description = "Standby in the second zone. AWS Academy may refuse it: verify before turning it on."
}

variable "backup_retention_period" {
  type        = number
  default     = 7
  description = "Days of automated backups and point-in-time recovery (the primary backup, V-13). At least 1: never off."
  validation {
    condition     = var.backup_retention_period >= 1 && var.backup_retention_period <= 35
    error_message = "backup_retention_period is between 1 and 35 days."
  }
}

variable "backup_window" {
  type        = string
  default     = "07:00-08:00" # UTC = 02:00-03:00 in Ecuador
  description = "Daily backup window (UTC)."
}

variable "deletion_protection" {
  type        = bool
  default     = false
  description = "Refuse to delete the instance (production true). Turn it off, apply, then destroy."
}

variable "skip_final_snapshot" {
  type        = bool
  default     = false
  description = "false: a snapshot named <name>-postgres-final is taken when the instance is destroyed."
}

variable "logical_replication" {
  type        = bool
  default     = false
  description = "rds.logical_replication=1 and a cap on the WAL kept by replication slots (Debezium, T06). Needs a reboot."
}

variable "max_slot_wal_keep_size_mb" {
  type        = number
  default     = 2048
  description = "Cap of WAL kept for a stalled replication slot, so it cannot fill the disk (T06). Used with logical_replication."
}

variable "master_username" {
  type        = string
  default     = "yawar_admin"
  description = "Master user. It only creates the databases and roles of the services; the services never use it."
}

variable "manage_master_user_password" {
  type        = bool
  default     = true
  description = <<-EOT
    true: RDS creates and rotates the master password in AWS Secrets Manager; Terraform never sees it (not in the state).
    false (fallback if the lab refuses Secrets Manager): a random password is generated, kept in the state and
    stored in an SSM SecureString at /yawar/<environment>/rds/master-password.
  EOT
}

variable "apply_immediately" {
  type        = bool
  default     = false
  description = "Apply changes now instead of in the maintenance window."
}
