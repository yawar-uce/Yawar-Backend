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
  mock_data "aws_eip" {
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
  name       = "yawar-qa"
  node_count = 1
  admin_cidr = "198.51.100.7/32"

  downloads_bucket = "yawar-qa-downloads-123456789012"
}

run "single_node" {
  command = apply

  assert {
    condition     = length(aws_instance.node) == 1 && aws_instance.node[0].instance_type == "t3.large"
    error_message = "qa is one t3.large"
  }
  assert {
    condition     = aws_instance.node[0].iam_instance_profile == "LabInstanceProfile"
    error_message = "nodes use the lab instance profile"
  }
  assert {
    condition     = aws_instance.node[0].metadata_options[0].http_tokens == "required" && aws_instance.node[0].metadata_options[0].http_put_response_hop_limit == 1
    error_message = "pods must not reach the instance metadata"
  }
  assert {
    condition     = toset([for r in aws_vpc_security_group_ingress_rule.web : r.from_port]) == toset([80, 443])
    error_message = "only HTTP and HTTPS are public"
  }
  assert {
    condition     = length(aws_lb.this) == 0 && length(aws_eip_association.this) == 1 && alltrue([for r in aws_vpc_security_group_ingress_rule.web : r.cidr_ipv4 == "0.0.0.0/0"]) && !strcontains(aws_instance.node[0].user_data, "proxy-protocol")
    error_message = "without load balancer: the node holds the Elastic IP and serves the web"
  }
  assert {
    condition     = data.aws_eip.this.tags["Name"] == "yawar-qa" && aws_eip_association.this[0].allocation_id == data.aws_eip.this.id && aws_eip_association.this[0].instance_id == aws_instance.node[0].id
    error_message = "the Elastic IP is the one of the persistent root, found by its Name tag: this module only associates it"
  }
  assert {
    condition     = output.public_ip == "203.0.113.10" && output.public_ips == ["203.0.113.10"] && output.public_url == "https://yawar-qa-203-0-113-10.sslip.io"
    error_message = "the public address, the list for the DNS records and the sslip.io host come from that Elastic IP"
  }
  assert {
    condition     = length(aws_eip_association.bastion) == 0
    error_message = "no Elastic IP for a bastion unless bastion_elastic_ip asks for it"
  }
  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.ssh_admin) == 1 && aws_vpc_security_group_ingress_rule.ssh_admin[0].cidr_ipv4 == "198.51.100.7/32"
    error_message = "SSH only from the administrator"
  }
  assert {
    condition     = length(aws_instance.bastion) == 0 && length(aws_ec2_instance_state.node) == 1
    error_message = "no bastion; the node is kept running"
  }
  assert {
    condition     = aws_instance.node[0].associate_public_ip_address
    error_message = "a qa node declares its public address"
  }
  assert {
    condition     = output.ecr_registry == "123456789012.dkr.ecr.us-east-1.amazonaws.com"
    error_message = "the registry of the account is still published: the repositories live in the persistent root"
  }
  assert {
    condition     = output.downloads_bucket == "yawar-qa-downloads-123456789012"
    error_message = "the downloads bucket is the one created by the script"
  }
  assert {
    condition     = output.public_url == "https://yawar-qa-203-0-113-10.sslip.io"
    error_message = "public URL from the Elastic IP"
  }
  assert {
    condition     = strcontains(aws_instance.node[0].user_data, "kubeadm init") && strcontains(aws_instance.node[0].user_data, "taint nodes --all") && !strcontains(aws_instance.node[0].user_data, "kubeadm join")
    error_message = "a single node initialises the cluster and runs workloads"
  }
}

run "ssh_open_to_the_world_is_refused" {
  command = plan
  variables {
    admin_cidr = "0.0.0.0/0"
  }
  expect_failures = [var.admin_cidr]
}

run "instances_over_the_lab_limit_are_refused" {
  command = plan
  variables {
    instance_type = "t3.xlarge"
  }
  expect_failures = [var.instance_type]
}

run "one_node_per_service" {
  command = plan

  variables {
    service_nodes = [{ name = "ms-donors", instance_type = "t3.medium" }]
  }

  assert {
    condition     = length(aws_instance.node) == var.node_count + 1
    error_message = "A service node must be added after the node_count nodes."
  }
  assert {
    condition     = aws_instance.node[var.node_count].instance_type == "t3.medium"
    error_message = "The service node takes its own instance type."
  }
  assert {
    condition     = endswith(aws_instance.node[var.node_count].private_ip, ".${100 + var.node_count}")
    error_message = "A service node takes an address of its own range."
  }
}

run "a_bastion_address_needs_a_bastion" {
  command = plan
  variables {
    bastion_elastic_ip = true
  }
  expect_failures = [var.bastion_elastic_ip]
}
