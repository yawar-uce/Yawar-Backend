# Runs without AWS: terraform test (mocked provider).
mock_provider "aws" {
  mock_data "aws_ssm_parameter" {
    defaults = { insecure_value = "ami-0123456789abcdef0" }
  }
  mock_data "aws_availability_zones" {
    defaults = { names = ["us-east-1a", "us-east-1b"] }
  }
  mock_data "aws_caller_identity" {
    defaults = { account_id = "123456789012" }
  }
  mock_data "aws_region" {
    defaults = { region = "us-east-1" }
  }
  mock_data "aws_iam_role" {
    defaults = { arn = "arn:aws:iam::123456789012:role/LabRole" }
  }
  mock_resource "aws_eip" {
    defaults = { public_ip = "203.0.113.10" }
  }
  mock_resource "aws_lambda_function" {
    defaults = { arn = "arn:aws:lambda:us-east-1:123456789012:function:mock" }
  }
  mock_resource "aws_cloudwatch_event_rule" {
    defaults = { arn = "arn:aws:events:us-east-1:123456789012:rule/mock" }
  }
}

variables {
  admin_cidr       = "198.51.100.7/32"
  downloads_bucket = "yawar-qa-downloads-123456789012"
}

run "qa" {
  command = apply
  assert {
    condition     = length(output.node_instance_ids) == 4 && output.bastion_public_ip != null && length(split(",", output.node_roles)) == 3
    error_message = "qa has the platform node, one node per microservice and a bastion."
  }
  assert {
    condition     = output.public_url == "https://yawar-qa-203-0-113-10.sslip.io"
    error_message = "qa public URL"
  }
}

run "qa_with_a_domain" {
  command = apply
  variables {
    public_host = "qa.yawar.example.org"
  }
  assert {
    condition     = output.public_url == "https://qa.yawar.example.org" && output.public_ips == "203.0.113.10"
    error_message = "qa uses the domain of PUBLIC_HOST and its A record points to the node address"
  }
}

run "rds_is_off_by_default" {
  command = apply
  assert {
    condition     = length(module.rds) == 0 && output.rds_address == null && output.rds_master_user_secret_arn == null && output.rds_engine_major_version == null
    error_message = "without rds_enabled nothing of RDS is created (the plan of today does not change)"
  }
}

run "rds_in_qa" {
  command = apply
  variables {
    rds_enabled = true
  }
  assert {
    condition     = length(module.rds) == 1 && length(module.rds[0].subnet_ids) == 2
    error_message = "RDS has two data subnets"
  }
  assert {
    condition     = module.rds[0].multi_az == false && module.rds[0].backup_retention_period == 1
    error_message = "qa is single zone by default with one day of backups"
  }
  assert {
    condition     = module.rds[0].deletion_protection == false && module.rds[0].skip_final_snapshot == true && module.rds[0].final_snapshot_identifier == null
    error_message = "qa has no deletion protection and no final snapshot: turning rds_enabled off deletes the data (ADR-050)"
  }
  assert {
    condition     = module.rds[0].identifier == "yawar-qa-postgres"
    error_message = "the qa instance is named yawar-qa-postgres"
  }
}

run "edge_api_is_off_by_default" {
  command = apply
  assert {
    condition     = length(module.edge_api) == 0 && output.edge_api_url == null
    error_message = "without edge_api_enabled nothing of the Edge API is created (the plan of today does not change)"
  }
}

run "edge_api_needs_a_load_balancer" {
  command = plan
  variables {
    edge_api_enabled = true
  }
  expect_failures = [terraform_data.edge_api_needs_a_load_balancer]
}

# The values the DNS records, the certificate and the clients depend on (YAW-353): they must not move when the
# Elastic IP changes owner.
run "public_addresses_are_pinned" {
  command = apply
  assert {
    condition     = output.public_ip == "203.0.113.10" && output.public_ips == "203.0.113.10"
    error_message = "qa publishes the Elastic IP of the node, and only that address"
  }
  assert {
    condition     = output.public_url == "https://yawar-qa-203-0-113-10.sslip.io"
    error_message = "the sslip.io host is built from the Elastic IP"
  }
}
