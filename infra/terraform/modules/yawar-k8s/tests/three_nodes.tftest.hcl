# Own state (a running node keeps its first user data). Runs without AWS: terraform test (mocked provider).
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
  mock_resource "aws_lb" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:loadbalancer/net/mock/1" }
  }
  mock_resource "aws_lb_target_group" {
    defaults = { arn = "arn:aws:elasticloadbalancing:us-east-1:123456789012:targetgroup/mock/1" }
  }
  mock_resource "aws_security_group" {
    defaults = { id = "sg-0123456789abcdef0" }
  }
  mock_resource "aws_cloudwatch_event_rule" {
    defaults = { arn = "arn:aws:events:us-east-1:123456789012:rule/mock" }
  }
}

variables {
  name       = "yawar-production"
  node_count = 3
  bastion    = true
  admin_cidr = "198.51.100.7/32"

  downloads_bucket = "yawar-production-downloads-123456789012"
}

run "three_nodes_with_bastion" {
  command = apply

  assert {
    condition     = length(aws_instance.node) == 3 && length(aws_instance.bastion) == 1
    error_message = "three nodes and a bastion"
  }
  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.ssh_admin) == 0 && length(aws_vpc_security_group_ingress_rule.ssh_from_bastion) == 1 && aws_vpc_security_group_ingress_rule.bastion_ssh[0].cidr_ipv4 == "198.51.100.7/32"
    error_message = "the nodes accept SSH only from the bastion"
  }
  assert {
    condition     = strcontains(aws_instance.node[1].user_data, "kubeadm join 10.0.1.10:6443") && !strcontains(aws_instance.node[1].user_data, "kubeadm init") && !strcontains(aws_instance.node[0].user_data, "taint nodes --all")
    error_message = "workers join the control plane"
  }
}
