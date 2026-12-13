# Amazon RDS for PostgreSQL for the services that keep their data in PostgreSQL (ADR-050, YAW-103). Single instance,
# private: two data subnets without any route out, a security group that only the Kubernetes nodes can use, storage
# encrypted, automated backups on, no public address. The per-service databases and roles are NOT created here: Terraform
# would need a network path to a private instance and would hold their passwords. A Helm Job inside the cluster creates
# them (deploy/helm/yawar, "RDS" in its README) with the master secret and the passwords of the Kubernetes Secrets.

data "aws_availability_zones" "available" {
  state = "available"
}

locals {
  zones                   = slice(data.aws_availability_zones.available.names, 0, 2)
  identifier              = "${var.name}-postgres"
  parameter_group_family  = "postgres${var.engine_major_version}"
  master_password_managed = var.manage_master_user_password
}

# ---- Network: data subnets in two zones, no internet route ----
resource "aws_subnet" "data" {
  count                   = 2
  vpc_id                  = var.vpc_id
  cidr_block              = var.subnet_cidrs[count.index]
  availability_zone       = local.zones[count.index]
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-data-${count.index}" }
}

# An explicit route table with only the local route (no internet gateway, no NAT).
resource "aws_route_table" "data" {
  vpc_id = var.vpc_id
  tags   = { Name = "${var.name}-data" }
}

resource "aws_route_table_association" "data" {
  count          = 2
  subnet_id      = aws_subnet.data[count.index].id
  route_table_id = aws_route_table.data.id
}

resource "aws_db_subnet_group" "this" {
  name        = local.identifier
  description = "Yawar PostgreSQL data subnets"
  subnet_ids  = aws_subnet.data[*].id
  tags        = { Name = local.identifier }
}

# ---- Security group: PostgreSQL only from the Kubernetes nodes; no other ingress and no egress ----
resource "aws_security_group" "this" {
  name        = local.identifier
  description = "Yawar PostgreSQL (RDS)"
  vpc_id      = var.vpc_id
  tags        = { Name = local.identifier }
}

resource "aws_vpc_security_group_ingress_rule" "postgres_from_nodes" {
  security_group_id            = aws_security_group.this.id
  referenced_security_group_id = var.nodes_security_group_id
  ip_protocol                  = "tcp"
  from_port                    = 5432
  to_port                      = 5432
  description                  = "PostgreSQL from the Kubernetes nodes"
}

# ---- Parameters ----
# name_prefix + create_before_destroy: a parameter group is bound to an engine family, so a major version upgrade needs
# a new group while the instance still uses the old one; a fixed name would make the replacement fail.
resource "aws_db_parameter_group" "this" {
  name_prefix = "${local.identifier}-"
  family      = local.parameter_group_family
  description = "Yawar PostgreSQL parameters"

  parameter {
    name         = "rds.force_ssl"
    value        = "1"
    apply_method = "pending-reboot"
  }

  dynamic "parameter" {
    for_each = var.logical_replication ? {
      "rds.logical_replication" = "1"
      "max_slot_wal_keep_size"  = tostring(var.max_slot_wal_keep_size_mb)
      "max_replication_slots"   = "10"
      "max_wal_senders"         = "10"
    } : {}
    content {
      name         = parameter.key
      value        = parameter.value
      apply_method = "pending-reboot"
    }
  }

  lifecycle {
    create_before_destroy = true
  }

  tags = { Name = local.identifier }
}

# ---- Master password: managed by RDS in Secrets Manager (default), or a random one in an SSM SecureString ----
resource "random_password" "master" {
  count   = local.master_password_managed ? 0 : 1
  length  = 32
  special = false # letters and digits: it travels in URLs and shell variables
}

resource "aws_ssm_parameter" "master_password" {
  count       = local.master_password_managed ? 0 : 1
  name        = "/yawar/${var.environment}/rds/master-password"
  type        = "SecureString"
  value       = random_password.master[0].result
  description = "Master password of ${local.identifier}; read by the deployment, never printed"
}

# The final snapshot has a unique name: a snapshot left by an earlier destroy with the same name would make the next
# destroy fail ("snapshot already exists") after it had deleted nothing. Kept in the state, so the plan does not change.
resource "random_id" "final_snapshot" {
  count       = var.skip_final_snapshot ? 0 : 1
  byte_length = 4
  keepers     = { identifier = local.identifier }
}

# ---- The instance ----
resource "aws_db_instance" "this" {
  identifier     = local.identifier
  engine         = "postgres"
  engine_version = var.engine_major_version
  instance_class = var.instance_class

  allocated_storage = var.allocated_storage_gb
  storage_type      = "gp3"
  storage_encrypted = true

  username                    = var.master_username
  manage_master_user_password = local.master_password_managed ? true : null
  password                    = local.master_password_managed ? null : random_password.master[0].result

  db_subnet_group_name   = aws_db_subnet_group.this.name
  vpc_security_group_ids = [aws_security_group.this.id]
  parameter_group_name   = aws_db_parameter_group.this.name
  publicly_accessible    = false
  multi_az               = var.multi_az
  port                   = 5432

  backup_retention_period   = var.backup_retention_period
  backup_window             = var.backup_window
  copy_tags_to_snapshot     = true
  deletion_protection       = var.deletion_protection
  skip_final_snapshot       = var.skip_final_snapshot
  final_snapshot_identifier = var.skip_final_snapshot ? null : "${local.identifier}-final-${random_id.final_snapshot[0].hex}"

  auto_minor_version_upgrade   = true
  apply_immediately            = var.apply_immediately
  monitoring_interval          = 0 # enhanced monitoring needs an IAM role, which the lab does not allow creating
  performance_insights_enabled = false

  tags = { Name = local.identifier }
}
