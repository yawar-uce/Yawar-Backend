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
  mock_data "aws_eip" {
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
  mock_resource "aws_lb_listener" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:listener/net/mock/1/2" }
  }
  mock_resource "aws_cloudwatch_log_group" {
    defaults = { arn = "arn:aws:logs:us-east-1:123456789012:log-group:/aws/apigateway/yawar-production-edge" }
  }
  mock_resource "aws_lambda_function" {
    defaults = { arn = "arn:aws:lambda:us-east-1:123456789012:function:mock" }
  }
  mock_resource "aws_cloudwatch_event_rule" {
    defaults = { arn = "arn:aws:events:us-east-1:123456789012:rule/mock" }
  }
}

# The Elastic IP of the second load balancer zone gets its own address: the order of public_ips is pinned below. For
# the whole file: the runs share one state, and an override only takes effect when the resource is created.
override_data {
  target = module.cluster.data.aws_eip.lb_extra
  values = { public_ip = "203.0.113.20" }
}

override_data {
  target = module.cluster.data.aws_eip.bastion
  values = { public_ip = "203.0.113.30" }
}

variables {
  admin_cidr       = "198.51.100.7/32"
  downloads_bucket = "yawar-production-downloads-123456789012"
}

run "production" {
  command = apply
  assert {
    condition     = length(output.node_instance_ids) == 6 && length(split(",", output.node_roles)) == 3
    error_message = "production has three platform nodes and one node per microservice"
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

run "edge_api_is_off_by_default" {
  command = apply
  assert {
    condition     = length(module.edge_api) == 0 && output.edge_api_url == null && output.edge_api_access_log_group == null
    error_message = "without edge_api_enabled nothing of the Edge API is created (the plan of today does not change)"
  }
}

run "edge_api_in_production" {
  command = apply
  variables {
    edge_api_enabled = true
  }
  assert {
    condition     = length(module.edge_api) == 1 && module.edge_api[0].access_log_group == "/aws/apigateway/yawar-production-edge"
    error_message = "the Edge API in front of the load balancer of production"
  }
  assert {
    condition     = module.edge_api[0].jwt_issuer == "${output.public_url}/auth/realms/yawar-production" && module.edge_api[0].jwt_issuer == "https://yawar-production-203-0-113-10.sslip.io/auth/realms/yawar-production"
    error_message = "the issuer is the public URL plus the realm of production (yawar-production), the value of KEYCLOAK_ISSUER_URI"
  }
  assert {
    condition     = module.edge_api[0].upstream_host == "yawar-production-203-0-113-10.sslip.io" && module.edge_api[0].upstream_host == trimprefix(output.public_url, "https://")
    error_message = "the certificate of the load balancer is checked against the public host"
  }
  assert {
    condition     = length(module.edge_api[0].integration_request_parameters) == 1 && module.edge_api[0].integration_request_parameters["overwrite:header.host"] == "yawar-production-203-0-113-10.sslip.io"
    error_message = "by default the Host header sent to ingress-nginx is the public host"
  }
}

run "edge_api_host_override_can_be_turned_off" {
  command = apply
  variables {
    edge_api_enabled          = true
    edge_override_host_header = false
  }
  assert {
    condition     = length(module.edge_api[0].integration_request_parameters) == 0
    error_message = "with edge_override_host_header = false nothing maps the Host header (host-less Ingress rule fallback)"
  }
}

# The values the DNS records, the certificate and the clients depend on (YAW-353): they must not move when the
# Elastic IPs change owner. The second zone has its own address (top of the file), to pin the order too.
run "public_addresses_are_pinned" {
  command = apply
  assert {
    condition     = output.public_ip == "203.0.113.10" && output.public_ips == "203.0.113.10 203.0.113.20"
    error_message = "production publishes one Elastic IP per load balancer zone, the first zone first"
  }
  assert {
    condition     = output.public_url == "https://yawar-production-203-0-113-10.sslip.io"
    error_message = "the sslip.io host is built from the Elastic IP of the first zone"
  }
  assert {
    condition     = output.bastion_public_ip == "203.0.113.30"
    error_message = "the bastion of production takes its own Elastic IP, which is none of the public host"
  }
}
