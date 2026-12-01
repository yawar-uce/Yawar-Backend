# Own state, as a new cluster (a running node keeps its first user data). Runs without AWS: mocked provider.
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

run "load_balancer" {
  command = apply
  variables {
    load_balancer = true
  }

  assert {
    condition     = length(aws_lb.this) == 1 && aws_lb.this[0].load_balancer_type == "network" && !aws_lb.this[0].internal && length(aws_eip_association.this) == 0
    error_message = "an internet facing network load balancer holds the Elastic IP"
  }
  assert {
    condition     = toset([for l in aws_lb_listener.web : l.port]) == toset([80, 443]) && alltrue([for l in aws_lb_listener.web : l.protocol == "TCP"])
    error_message = "TCP 80 and 443 pass through"
  }
  assert {
    condition     = toset(keys(aws_lb_target_group_attachment.worker)) == toset(["80-node-1", "80-node-2", "443-node-1", "443-node-2"])
    error_message = "the targets are the two workers"
  }
  assert {
    condition     = alltrue([for g in aws_lb_target_group.web : g.proxy_protocol_v2 && tobool(g.preserve_client_ip) == false && g.health_check[0].protocol == "TCP"])
    error_message = "PROXY protocol with health checks"
  }
  assert {
    condition     = alltrue([for r in aws_vpc_security_group_ingress_rule.web : r.cidr_ipv4 == null && r.referenced_security_group_id != null])
    error_message = "the nodes accept web traffic only from the load balancer"
  }
  assert {
    condition     = strcontains(aws_instance.node[0].user_data, "use-proxy-protocol=true --set-string controller.config.proxy-real-ip-cidr=10.0.0.0/16")
    error_message = "the ingress reads the PROXY protocol"
  }
}

run "domain_with_a_scheme_is_refused" {
  command = plan
  variables {
    public_host = "https://yawar.example.org"
  }
  expect_failures = [var.public_host]
}
