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
  mock_resource "aws_security_group" {
    defaults = { id = "sg-0123456789abcdef0" }
  }
  mock_resource "aws_lb" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:loadbalancer/net/mock/1" }
  }
  mock_resource "aws_lb_target_group" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:targetgroup/mock/1" }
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
  downloads_bucket = "yawar-production-downloads-123456789012"
}

run "production" {
  command = apply
  assert {
    condition     = length(output.node_instance_ids) == 3
    error_message = "production has three nodes"
  }
  assert {
    condition     = output.public_url == "https://yawar-production-203-0-113-10.sslip.io" && output.public_ip == "203.0.113.10"
    error_message = "public URL from the address of the load balancer"
  }
  assert {
    condition     = length(aws_lambda_function.nightly_stop) == 0 && length(aws_cloudwatch_event_rule.nightly_stop) == 0 && length(aws_cloudwatch_event_target.nightly_stop) == 0 && length(aws_lambda_permission.nightly_stop) == 0
    error_message = "production is not stopped at night"
  }
}

run "private_network_in_two_zones" {
  command = apply
  assert {
    condition     = module.cluster.vpc_cidr == "10.20.0.0/16" && length(module.cluster.public_subnet_ids) == 2 && length(module.cluster.private_subnet_ids) == 2
    error_message = "production has its own VPC with public and private subnets in two zones"
  }
  assert {
    condition     = length(split(" ", output.public_ips)) == 2
    error_message = "one public address per load balancer zone (both go in the DNS A records)"
  }
}

run "domain" {
  command = apply
  variables {
    public_host = "yawar.example.org"
  }
  assert {
    condition     = output.public_url == "https://yawar.example.org"
    error_message = "PUBLIC_HOST replaces the sslip.io name"
  }
}

run "nightly_stop_can_be_turned_on" {
  command = apply
  variables {
    nightly_stop = true
  }
  assert {
    condition     = aws_cloudwatch_event_rule.nightly_stop[0].schedule_expression == "cron(0 5 * * ? *)" && aws_lambda_function.nightly_stop[0].role == "arn:aws:iam::123456789012:role/LabRole" && length(aws_cloudwatch_event_target.nightly_stop) == 1 && length(aws_lambda_permission.nightly_stop) == 1
    error_message = "nightly stop with the lab role"
  }
  assert {
    condition     = aws_lambda_function.nightly_stop[0].environment[0].variables["ENVIRONMENT"] == "production"
    error_message = "the Lambda only stops production"
  }
}

run "rds_is_off_by_default" {
  command = apply
  assert {
    condition     = length(module.rds) == 0 && output.rds_address == null && output.rds_engine_major_version == null
    error_message = "without rds_enabled nothing of RDS is created (the plan of today does not change)"
  }
}

run "rds_in_production" {
  command = apply
  variables {
    rds_enabled = true
  }
  assert {
    condition     = length(module.rds) == 1 && module.rds[0].identifier == "yawar-production-postgres" && length(module.rds[0].subnet_ids) == 2
    error_message = "production RDS with two data subnets"
  }
  assert {
    condition     = module.rds[0].multi_az == true && module.rds[0].deletion_protection == true
    error_message = "production defaults reach the module: Multi-AZ and deletion protection"
  }
  assert {
    condition     = module.rds[0].skip_final_snapshot == false && startswith(module.rds[0].final_snapshot_identifier, "yawar-production-postgres-final-") && module.rds[0].backup_retention_period == 7
    error_message = "production defaults reach the module: a final snapshot with a unique name and 7 days of backups"
  }
  assert {
    condition     = output.rds_engine_major_version == "16"
    error_message = "the major version is published for the deployment"
  }
}

run "rds_multi_az_can_be_refused_by_the_lab" {
  command = plan
  variables {
    rds_enabled  = true
    rds_multi_az = false
  }
  assert {
    condition     = module.rds[0].multi_az == false
    error_message = "multi_az is overridable and the override reaches the module"
  }
}
