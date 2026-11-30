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
  downloads_bucket = "yawar-production-downloads-123456789012"
}

run "production" {
  command = apply
  assert {
    condition     = length(output.node_instance_ids) == 3
    error_message = "production has three nodes"
  }
  assert {
    condition     = aws_cloudwatch_event_rule.nightly_stop.schedule_expression == "cron(0 5 * * ? *)" && aws_lambda_function.nightly_stop.role == "arn:aws:iam::123456789012:role/LabRole"
    error_message = "nightly stop with the lab role"
  }
  assert {
    condition     = aws_lambda_function.nightly_stop.environment[0].variables["ENVIRONMENT"] == "production"
    error_message = "the Lambda only stops production"
  }
}
