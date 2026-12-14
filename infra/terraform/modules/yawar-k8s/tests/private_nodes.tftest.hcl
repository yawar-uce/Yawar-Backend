# Production network tier (YAW-228). Own state. Runs without AWS: mocked provider.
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
  mock_resource "aws_eip" {
    defaults = { public_ip = "203.0.113.10" }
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
  mock_resource "aws_instance" {
    defaults = { primary_network_interface_id = "eni-0123456789abcdef0" }
  }
}

variables {
  name               = "yawar-production"
  vpc_cidr           = "10.20.0.0/16"
  availability_zones = 2
  private_nodes      = true
  node_count         = 3
  bastion            = true
  load_balancer      = true
  admin_cidr         = "198.51.100.7/32"

  downloads_bucket = "yawar-production-downloads-123456789012"
}

run "private_nodes_behind_a_nat_bastion" {
  command = apply

  assert {
    condition     = [for s in aws_subnet.public : s.cidr_block] == ["10.20.1.0/24", "10.20.2.0/24"] && [for s in aws_subnet.private : s.cidr_block] == ["10.20.11.0/24", "10.20.12.0/24"]
    error_message = "public and private subnets in two zones"
  }
  assert {
    condition     = toset([for s in aws_subnet.private : s.availability_zone]) == toset(["us-east-1a", "us-east-1b"]) && alltrue([for s in aws_subnet.private : !s.map_public_ip_on_launch])
    error_message = "private subnets spread over two zones, without public addresses"
  }
  assert {
    condition     = [for n in aws_instance.node : n.private_ip] == ["10.20.11.10", "10.20.12.11", "10.20.11.12"]
    error_message = "the control plane in the first zone, the workers alternate"
  }
  assert {
    condition     = strcontains(aws_instance.node[1].user_data, "kubeadm join 10.20.11.10:6443") && strcontains(aws_instance.node[0].user_data, "proxy-real-ip-cidr=10.20.0.0/16")
    error_message = "the workers join the control plane over the private network"
  }
  assert {
    condition     = one(aws_route_table.private[0].route).network_interface_id == "eni-0123456789abcdef0" && length(aws_route_table_association.private) == 2
    error_message = "the private subnets go out through the bastion"
  }
  assert {
    condition     = !aws_instance.bastion[0].source_dest_check && strcontains(aws_instance.bastion[0].user_data, "MASQUERADE") && strcontains(aws_instance.bastion[0].user_data, "10.20.0.0/16")
    error_message = "the bastion is the NAT instance of the VPC"
  }
  assert {
    condition     = length(aws_vpc_security_group_ingress_rule.bastion_nat) == 1 && length(aws_eip_association.this) == 0
    error_message = "the bastion accepts traffic from the nodes; no node holds a public address"
  }
  assert {
    condition     = alltrue([for n in aws_instance.node : !n.associate_public_ip_address]) && aws_instance.bastion[0].associate_public_ip_address
    error_message = "the public address is declared: none on the nodes, one on the bastion"
  }
  assert {
    condition     = length(aws_lb.this[0].subnet_mapping) == 2 && length(aws_eip.lb_extra) == 1 && aws_lb.this[0].enable_cross_zone_load_balancing
    error_message = "the load balancer spans both zones"
  }
}

run "private_nodes_need_the_nat_bastion" {
  command = plan
  variables {
    bastion = false
  }
  expect_failures = [var.private_nodes]
}
