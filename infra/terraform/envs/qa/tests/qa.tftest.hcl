# Runs without AWS: terraform test (mocked provider).
mock_provider "aws" {
  mock_data "aws_ssm_parameter" {
    defaults = { insecure_value = "ami-0123456789abcdef0" }
  }
  mock_data "aws_availability_zones" {
    defaults = { names = ["us-east-1a"] }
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
    condition     = length(output.node_instance_ids) == 1 && output.bastion_public_ip != null
    error_message = "qa is a single node with a bastion (YAW-234)"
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
