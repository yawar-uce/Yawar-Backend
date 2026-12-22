# A Kubernetes cluster (kubeadm) on EC2 for AWS Academy (YAW-228). Two network tiers:
#   - qa (default): one public subnet in one zone, the node holds the Elastic IP, HTTP and HTTPS open.
#   - production (private_nodes): public subnets in two zones for the load balancer and the bastion, private subnets
#     in two zones for the nodes; the bastion is also the NAT instance (no NAT gateway cost).
# SSH only from one address (directly or through the bastion).

data "aws_availability_zones" "available" {
  state = "available"
}

data "aws_ssm_parameter" "ubuntu" {
  name = "/aws/service/canonical/ubuntu/server/24.04/stable/current/amd64/hvm/ebs-gp3/ami-id"
}

locals {
  vpc_cidr = var.vpc_cidr
  zones    = [for i in range(var.availability_zones) : element(data.aws_availability_zones.available.names, i)]
  # 10.x.1.0/24, 10.x.2.0/24 public; 10.x.11.0/24, 10.x.12.0/24 private. qa keeps 10.0.1.0/24 and 10.0.1.10.
  public_cidrs  = [for i in range(var.availability_zones) : cidrsubnet(var.vpc_cidr, 8, 1 + i)]
  private_cidrs = var.private_nodes ? [for i in range(var.availability_zones) : cidrsubnet(var.vpc_cidr, 8, 11 + i)] : []
  # Node i goes to zone i % zones: the control plane in the first zone, the workers alternate.
  node_cidrs  = var.private_nodes ? local.private_cidrs : local.public_cidrs
  total_nodes = var.node_count + length(var.service_nodes)
  # Service nodes use a higher range: a host of the public subnet (the bastion) gets a random address, and one of the
  # low ones was already taken in qa.
  node_ips         = [for i in range(local.total_nodes) : cidrhost(local.node_cidrs[i % var.availability_zones], (i < var.node_count ? 10 : 100) + i)]
  control_plane_ip = local.node_ips[0]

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
  count                   = var.availability_zones
  vpc_id                  = aws_vpc.this.id
  cidr_block              = local.public_cidrs[count.index]
  availability_zone       = local.zones[count.index]
  map_public_ip_on_launch = !var.private_nodes # qa: outbound access without NAT
  tags                    = { Name = "${var.name}-public-${count.index}" }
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
  count          = var.availability_zones
  subnet_id      = aws_subnet.public[count.index].id
  route_table_id = aws_route_table.public.id
}

moved {
  from = aws_subnet.public
  to   = aws_subnet.public[0]
}

moved {
  from = aws_route_table_association.public
  to   = aws_route_table_association.public[0]
}

# ---- Private subnets (production): no public address; outbound through the bastion, inbound only from the NLB ----
resource "aws_subnet" "private" {
  count                   = length(local.private_cidrs)
  vpc_id                  = aws_vpc.this.id
  cidr_block              = local.private_cidrs[count.index]
  availability_zone       = local.zones[count.index]
  map_public_ip_on_launch = false
  tags                    = { Name = "${var.name}-private-${count.index}" }
}

resource "aws_route_table" "private" {
  count  = var.private_nodes ? 1 : 0
  vpc_id = aws_vpc.this.id
  route {
    cidr_block           = "0.0.0.0/0"
    network_interface_id = aws_instance.bastion[0].primary_network_interface_id
  }
  tags = { Name = "${var.name}-private" }
}

resource "aws_route_table_association" "private" {
  count          = length(aws_subnet.private)
  subnet_id      = aws_subnet.private[count.index].id
  route_table_id = aws_route_table.private[0].id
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

# NAT instance: the nodes reach the internet (packages, ECR, SSM) through the bastion.
resource "aws_vpc_security_group_ingress_rule" "bastion_nat" {
  count                        = var.private_nodes ? 1 : 0
  security_group_id            = aws_security_group.bastion[0].id
  referenced_security_group_id = aws_security_group.nodes.id
  ip_protocol                  = "-1"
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
  count         = local.total_nodes
  ami           = data.aws_ssm_parameter.ubuntu.insecure_value
  instance_type = count.index < var.node_count ? var.instance_type : var.service_nodes[count.index - var.node_count].instance_type
  subnet_id     = (var.private_nodes ? aws_subnet.private[*].id : aws_subnet.public[*].id)[count.index % var.availability_zones]
  private_ip    = local.node_ips[count.index]
  # Stated, not left to the subnet default: qa nodes are public (outbound access without NAT), production nodes are not.
  associate_public_ip_address = !var.private_nodes
  vpc_security_group_ids      = [aws_security_group.nodes.id]
  iam_instance_profile        = var.instance_profile
  key_name                    = var.key_name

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

    precondition {
      condition     = local.total_nodes <= 8
      error_message = "node_count plus service_nodes must be at most 8 (the lab allows 9 instances, one may be the bastion)."
    }
  }

  # Private nodes download their packages at first boot: the NAT route and the bastion must exist first, with its
  # final public address (changing it would cut the downloads in progress).
  depends_on = [aws_route_table_association.public, aws_route_table_association.private, aws_ec2_instance_state.bastion, aws_eip_association.bastion]
}

resource "aws_instance" "bastion" {
  count         = var.bastion ? 1 : 0
  ami           = data.aws_ssm_parameter.ubuntu.insecure_value
  instance_type = var.bastion_instance_type
  subnet_id     = aws_subnet.public[0].id
  # Public on purpose: the bastion is the SSH entry (only from admin_cidr) and, with private_nodes, the NAT instance.
  associate_public_ip_address = true
  vpc_security_group_ids      = [aws_security_group.bastion[0].id]
  key_name                    = var.key_name
  source_dest_check           = !var.private_nodes # a NAT instance forwards packets that are not its own
  user_data                   = var.private_nodes ? templatefile("${path.module}/templates/nat.sh.tftpl", { vpc_cidr = local.vpc_cidr }) : null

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
  count       = local.total_nodes
  instance_id = aws_instance.node[count.index].id
  state       = "running"
}

resource "aws_ec2_instance_state" "bastion" {
  count       = var.bastion ? 1 : 0
  instance_id = aws_instance.bastion[0].id
  state       = "running"
}

# Fixed address of the environment: the public host name is derived from it. It goes to the control plane, or to the
# load balancer when there is one (nlb.tf). The persistent root (envs/<env>-persistent, YAW-350) owns it, so that it
# survives "terraform destroy" of this one: here it is only found by its Name tag and associated.
data "aws_eip" "this" {
  tags = { Name = var.name }
}

resource "aws_eip_association" "this" {
  count         = var.load_balancer ? 0 : 1
  allocation_id = data.aws_eip.this.id
  instance_id   = aws_instance.node[0].id
  depends_on    = [aws_internet_gateway.this, aws_ec2_instance_state.node]
}

# Production: the bastion takes its own address of the persistent root, a fixed SSH entry and a fixed outbound address
# of the private nodes (it is their NAT).
data "aws_eip" "bastion" {
  count = var.bastion_elastic_ip ? 1 : 0
  tags  = { Name = "${var.name}-bastion" }
}

resource "aws_eip_association" "bastion" {
  count         = var.bastion_elastic_ip ? 1 : 0
  allocation_id = data.aws_eip.bastion[0].id
  instance_id   = aws_instance.bastion[0].id
  depends_on    = [aws_internet_gateway.this, aws_ec2_instance_state.bastion]
}

moved {
  from = aws_eip_association.this
  to   = aws_eip_association.this[0]
}
