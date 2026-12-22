output "public_ip" {
  value = data.aws_eip.this.public_ip
}

output "public_url" {
  value = "https://${var.public_host != "" ? var.public_host : "${var.name}-${replace(data.aws_eip.this.public_ip, ".", "-")}.sslip.io"}"
}

output "control_plane_instance_id" {
  description = "Target of the deployment through SSM RunCommand."
  value       = aws_instance.node[0].id
}

output "node_instance_ids" {
  value = aws_instance.node[*].id
}

output "bastion_public_ip" {
  value = var.bastion_elastic_ip ? data.aws_eip.bastion[0].public_ip : one(aws_instance.bastion[*].public_ip)
}

output "ecr_registry" {
  value = "${data.aws_caller_identity.current.account_id}.dkr.ecr.${data.aws_region.current.region}.amazonaws.com"
}

output "downloads_bucket" {
  value = var.downloads_bucket
}

data "aws_caller_identity" "current" {}

data "aws_region" "current" {}

output "vpc_cidr" {
  value = aws_vpc.this.cidr_block
}

output "public_subnet_ids" {
  value = aws_subnet.public[*].id
}

output "private_subnet_ids" {
  value = aws_subnet.private[*].id
}

# Every public address of the environment (YAW-230): the DNS A records of a custom domain point to all of them.
# qa: the Elastic IP of the node. production: one Elastic IP per load balancer zone.
output "public_ips" {
  value = concat([data.aws_eip.this.public_ip], data.aws_eip.lb_extra[*].public_ip)
}

output "vpc_id" {
  value = aws_vpc.this.id
}

# The only source allowed to reach PostgreSQL on RDS (modules/rds).
output "nodes_security_group_id" {
  value = aws_security_group.nodes.id
}

# The Edge API (modules/edge-api) reaches the load balancer through a VPC Link. Empty without var.load_balancer (qa).
output "nlb_listener_arns" {
  description = "ARN of each TCP listener of the load balancer, by port (\"80\", \"443\")."
  value       = { for port, listener in aws_lb_listener.web : port => listener.arn }
}

output "nlb_security_group_id" {
  value = one(aws_security_group.nlb[*].id)
}

output "node_roles" {
  description = "\"<private ip>=<service>\" of every dedicated node, comma separated (node-deploy.sh labels and taints them)."
  value       = join(",", [for i, n in var.service_nodes : "${local.node_ips[var.node_count + i]}=${n.name}"])
}
