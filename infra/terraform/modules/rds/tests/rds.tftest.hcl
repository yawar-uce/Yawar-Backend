# Runs without AWS: terraform test (mocked provider).
mock_provider "aws" {
  mock_data "aws_availability_zones" {
    defaults = { names = ["us-east-1a", "us-east-1b", "us-east-1c"] }
  }
}

mock_provider "random" {}

variables {
  name                    = "yawar-qa"
  environment             = "qa"
  vpc_id                  = "vpc-0123456789abcdef0"
  subnet_cidrs            = ["10.0.21.0/24", "10.0.22.0/24"]
  nodes_security_group_id = "sg-0aaaaaaaaaaaaaaaa"
}

run "private_and_encrypted" {
  command = apply

  assert {
    condition     = aws_db_instance.this.storage_encrypted && !aws_db_instance.this.publicly_accessible
    error_message = "storage is encrypted and the instance has no public access"
  }
  assert {
    condition     = aws_db_instance.this.backup_retention_period > 0
    error_message = "automated backups are on"
  }
  assert {
    condition     = aws_db_instance.this.engine == "postgres" && aws_db_instance.this.storage_type == "gp3" && aws_db_instance.this.port == 5432
    error_message = "PostgreSQL on gp3"
  }
  assert {
    condition     = aws_db_instance.this.monitoring_interval == 0 && !aws_db_instance.this.performance_insights_enabled
    error_message = "no enhanced monitoring: it needs an IAM role"
  }
}

run "only_the_nodes_reach_postgresql" {
  command = apply

  assert {
    condition     = aws_vpc_security_group_ingress_rule.postgres_from_nodes.referenced_security_group_id == "sg-0aaaaaaaaaaaaaaaa" && aws_vpc_security_group_ingress_rule.postgres_from_nodes.cidr_ipv4 == null
    error_message = "5432 is open only to the security group of the nodes, never to a CIDR range"
  }
  assert {
    condition     = aws_vpc_security_group_ingress_rule.postgres_from_nodes.from_port == 5432 && aws_vpc_security_group_ingress_rule.postgres_from_nodes.to_port == 5432 && aws_vpc_security_group_ingress_rule.postgres_from_nodes.ip_protocol == "tcp"
    error_message = "only TCP 5432"
  }
  assert {
    condition     = contains(aws_db_instance.this.vpc_security_group_ids, aws_security_group.this.id) && length(aws_db_instance.this.vpc_security_group_ids) == 1
    error_message = "the instance uses only its own security group"
  }
}

# Terraform removes the default allow-all egress rule of a security group, and the module declares no egress rule at all:
# the instance cannot open connections to anything. No inline rules either: the single ingress rule is the resource above.
run "the_security_group_has_no_egress_and_no_inline_rules" {
  command = apply

  assert {
    condition     = length(aws_security_group.this.egress) == 0 && length(aws_security_group.this.ingress) == 0
    error_message = "the database security group has no inline rules and no egress rule"
  }
}

run "two_private_subnets" {
  command = apply

  assert {
    condition     = length(aws_subnet.data) == 2 && alltrue([for s in aws_subnet.data : !s.map_public_ip_on_launch]) && aws_subnet.data[0].availability_zone != aws_subnet.data[1].availability_zone
    error_message = "two data subnets in two zones without public addresses"
  }
  assert {
    condition     = length(aws_db_subnet_group.this.subnet_ids) == 2 && length(aws_route_table.data.route) == 0
    error_message = "the subnet group has both subnets and the route table has no route out"
  }
}

run "single_zone_by_default" {
  command = apply

  assert {
    condition     = !aws_db_instance.this.multi_az && output.multi_az == false
    error_message = "multi_az is off by default (the lab may refuse it) and the output says so"
  }
  assert {
    condition     = aws_db_parameter_group.this.name_prefix == "yawar-qa-postgres-" && output.engine_major_version == "16"
    error_message = "the parameter group is named with a prefix (a new family needs a new group) and the major version is an output"
  }
}

run "multi_az_follows_the_variable" {
  command = apply
  variables {
    multi_az = true
  }

  assert {
    condition     = aws_db_instance.this.multi_az && output.multi_az == true
    error_message = "multi_az follows the variable"
  }
}

run "master_password_is_not_in_the_state_by_default" {
  command = apply

  assert {
    condition     = aws_db_instance.this.manage_master_user_password == true && aws_db_instance.this.password == null
    error_message = "RDS manages the master password in Secrets Manager: Terraform has no password"
  }
  assert {
    condition     = length(random_password.master) == 0 && length(aws_ssm_parameter.master_password) == 0 && output.master_password_parameter == null
    error_message = "no generated password and no SSM parameter in the default mode"
  }
}

run "fallback_password_in_ssm" {
  command = apply
  variables {
    manage_master_user_password = false
  }

  assert {
    condition     = length(random_password.master) == 1 && aws_ssm_parameter.master_password[0].type == "SecureString" && aws_ssm_parameter.master_password[0].name == "/yawar/qa/rds/master-password"
    error_message = "the fallback keeps the password in an SSM SecureString"
  }
  assert {
    condition     = output.master_user_secret_arn == null && output.master_password_parameter == "/yawar/qa/rds/master-password"
    error_message = "the output points to the parameter, not to Secrets Manager"
  }
}

run "protection_and_final_snapshot" {
  command = apply
  variables {
    deletion_protection = true
    environment         = "production"
    name                = "yawar-production"
  }

  assert {
    condition     = aws_db_instance.this.deletion_protection && !aws_db_instance.this.skip_final_snapshot && startswith(aws_db_instance.this.final_snapshot_identifier, "yawar-production-postgres-final-")
    error_message = "production keeps deletion protection and takes a final snapshot"
  }
  assert {
    condition     = aws_db_instance.this.final_snapshot_identifier != "yawar-production-postgres-final" && length(random_id.final_snapshot) == 1
    error_message = "the snapshot name has a unique suffix: an old snapshot of the same name cannot block a destroy"
  }
  assert {
    condition     = output.deletion_protection == true && output.skip_final_snapshot == false && startswith(output.final_snapshot_identifier, "yawar-production-postgres-final-")
    error_message = "the outputs show the protection that the environment roots assert"
  }
}

run "no_final_snapshot_when_skipped" {
  command = apply
  variables {
    skip_final_snapshot = true
  }

  assert {
    condition     = aws_db_instance.this.skip_final_snapshot && aws_db_instance.this.final_snapshot_identifier == null && length(random_id.final_snapshot) == 0
    error_message = "a skipped final snapshot has no identifier"
  }
  assert {
    condition     = output.skip_final_snapshot == true && output.final_snapshot_identifier == null
    error_message = "the outputs show that no final snapshot is taken"
  }
}

run "logical_replication_parameters" {
  command = apply
  variables {
    logical_replication = true
  }

  assert {
    condition     = length(aws_db_parameter_group.this.parameter) == 5
    error_message = "force_ssl plus logical replication and a cap on the WAL of replication slots (T06)"
  }
}

run "backups_cannot_be_turned_off" {
  command = plan
  variables {
    backup_retention_period = 0
  }
  expect_failures = [var.backup_retention_period]
}

run "instance_class_above_the_lab_limit_is_refused" {
  command = plan
  variables {
    instance_class = "db.m5.large"
  }
  expect_failures = [var.instance_class]
}
