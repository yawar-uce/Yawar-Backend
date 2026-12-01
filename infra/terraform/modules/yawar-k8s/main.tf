# A Kubernetes cluster (kubeadm) on EC2 for AWS Academy: public subnet (no NAT gateway), Elastic IP on the control
# plane, HTTP and HTTPS open, SSH only from one address (directly or through the bastion).

data "aws_availability_zones" "available" {
  state = "available"
}

data "aws_ssm_parameter" "ubuntu" {
  name = "/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id"
}

locals {
  vpc_cidr         = "10.0.0.0/16"
  subnet_cidr      = "10.0.1.0/24"
  control_plane_ip = cidrhost(local.subnet_cidr, 10)

  # Versions installed by templates/node.sh.tftpl.
  versions = {
    kubernetes    = "1.36"
    helm          = "v3.22.1"
    helm_sha256   = "896cf63684a42a723d61c980369d6e588330927deb13676ca0d85006dd6da0ea"
    ecr_provider  = "v1.31.7"
    ecr_sha256    = "7644623e4ec9ad443ab352a8a5800a5180ee28741288be805286ba72bb8e7164"
    calico        = "v3.32.4"
    local_path    = "v0.0.36"
    ingress_nginx = "4.15.1"
    cert_manager  = "v1.21.3"
  }
}

resource "aws_vpc" "this" {
  cidr_block           = local.vpc_cidr
  enable_dns_support   = true
  enable_dns_hostnames = true
  tags                 = { Name = var.name }
}

resource "aws_internet_gateway" "this" {
  vpc_id = aws_vpc.this.id
  tags   = { Name = var.name }
}

resource "aws_subnet" "public" {
  vpc_id                  = aws_vpc.this.id
  cidr_block              = local.subnet_cidr
  availability_zone       = data.aws_availability_zones.available.names[0]
  map_public_ip_on_launch = true # outbound access without a NAT gateway
  tags                    = { Name = "${var.name}-public" }
}

resource "aws_route_table" "public" {
  vpc_id = aws_vpc.this.id
  route {
    cidr_block = "0.0.0.0/0"
    gateway_id = aws_internet_gateway.this.id
  }
  tags = { Name = "${var.name}-public" }
}

resource "aws_route_table_association" "public" {
  subnet_id      = aws_subnet.public.id
  route_table_id = aws_route_table.public.id
}

# ---- Security groups ----
resource "aws_security_group" "nodes" {
  name        = "${var.name}-nodes"
  description = "Yawar Kubernetes nodes"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name}-nodes" }
}

# Open to everyone, or only to the load balancer when there is one (nlb.tf).
resource "aws_vpc_security_group_ingress_rule" "web" {
  for_each                     = toset(["80", "443"])
  security_group_id            = aws_security_group.nodes.id
  cidr_ipv4                    = var.load_balancer ? null : "0.0.0.0/0"
  referenced_security_group_id = var.load_balancer ? aws_security_group.nlb[0].id : null
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
}

resource "aws_vpc_security_group_ingress_rule" "between_nodes" {
  security_group_id            = aws_security_group.nodes.id
  referenced_security_group_id = aws_security_group.nodes.id
  ip_protocol                  = "-1" # API server, kubelet and the pod network (IP in IP)
}

resource "aws_vpc_security_group_ingress_rule" "ssh_admin" {
  count             = var.bastion ? 0 : 1
  security_group_id = aws_security_group.nodes.id
  cidr_ipv4         = var.admin_cidr
  ip_protocol       = "tcp"
  from_port         = 22
  to_port           = 22
}

resource "aws_vpc_security_group_ingress_rule" "ssh_from_bastion" {
  count                        = var.bastion ? 1 : 0
  security_group_id            = aws_security_group.nodes.id
  referenced_security_group_id = aws_security_group.bastion[0].id
  ip_protocol                  = "tcp"
  from_port                    = 22
  to_port                      = 22
}

resource "aws_vpc_security_group_egress_rule" "nodes" {
  security_group_id = aws_security_group.nodes.id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

resource "aws_security_group" "bastion" {
  count       = var.bastion ? 1 : 0
  name        = "${var.name}-bastion"
  description = "Yawar bastion"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name}-bastion" }
}

resource "aws_vpc_security_group_ingress_rule" "bastion_ssh" {
  count             = var.bastion ? 1 : 0
  security_group_id = aws_security_group.bastion[0].id
  cidr_ipv4         = var.admin_cidr
  ip_protocol       = "tcp"
  from_port         = 22
  to_port           = 22
}

resource "aws_vpc_security_group_egress_rule" "bastion" {
  count             = var.bastion ? 1 : 0
  security_group_id = aws_security_group.bastion[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "-1"
}

# ---- Instances ----
# kubeadm bootstrap token (24 h): used once by the workers at their first boot.
resource "random_string" "token_id" {
  length  = 6
  upper   = false
  special = false
}

resource "random_password" "token_secret" {
  length  = 16
  upper   = false
  special = false
}

resource "aws_instance" "node" {
  count                  = var.node_count
  ami                    = data.aws_ssm_parameter.ubuntu.insecure_value
  instance_type          = var.instance_type
  subnet_id              = aws_subnet.public.id
  private_ip             = cidrhost(local.subnet_cidr, 10 + count.index)
  vpc_security_group_ids = [aws_security_group.nodes.id]
  iam_instance_profile   = var.instance_profile
  key_name               = var.key_name

  user_data = templatefile("${path.module}/templates/node.sh.tftpl", {
    role             = count.index == 0 ? "control-plane" : "worker"
    single_node      = var.node_count == 1
    control_plane_ip = local.control_plane_ip
    token            = "${random_string.token_id.result}.${random_password.token_secret.result}"
    v                = local.versions
    proxy_protocol   = var.load_balancer
    vpc_cidr         = local.vpc_cidr
  })

  metadata_options {
    http_tokens                 = "required"
    http_put_response_hop_limit = 1 # pods cannot reach the instance credentials or the user data
  }

  root_block_device {
    volume_size = var.root_volume_gb
    volume_type = "gp3"
    encrypted   = true
  }

  tags = { Name = "${var.name}-node-${count.index}" }

  # The data lives on the node disks: a newer AMI or script must not replace a running node.
  lifecycle {
    ignore_changes = [ami, user_data]
  }

  depends_on = [aws_route_table_association.public]
}

resource "aws_instance" "bastion" {
  count                  = var.bastion ? 1 : 0
  ami                    = data.aws_ssm_parameter.ubuntu.insecure_value
  instance_type          = "t3.micro"
  subnet_id              = aws_subnet.public.id
  vpc_security_group_ids = [aws_security_group.bastion[0].id]
  key_name               = var.key_name

  metadata_options {
    http_tokens = "required"
  }

  root_block_device {
    encrypted = true
  }

  tags = { Name = "${var.name}-bastion" }

  lifecycle {
    ignore_changes = [ami]
  }
}

# The lab stops the instances at the end of a session (and the nightly Lambda in production): apply starts them again.
resource "aws_ec2_instance_state" "node" {
  count       = var.node_count
  instance_id = aws_instance.node[count.index].id
  state       = "running"
}

resource "aws_ec2_instance_state" "bastion" {
  count       = var.bastion ? 1 : 0
  instance_id = aws_instance.bastion[0].id
  state       = "running"
}

# Fixed address of the environment: the public host name is derived from it. It belongs to the control plane, or to
# the load balancer when there is one (nlb.tf).
resource "aws_eip" "this" {
  domain = "vpc"
  tags   = { Name = var.name }
}

resource "aws_eip_association" "this" {
  count         = var.load_balancer ? 0 : 1
  allocation_id = aws_eip.this.id
  instance_id   = aws_instance.node[0].id
  depends_on    = [aws_internet_gateway.this, aws_ec2_instance_state.node]
}

moved {
  from = aws_eip_association.this
  to   = aws_eip_association.this[0]
}
