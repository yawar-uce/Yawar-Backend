# Network Load Balancer in front of the ingress of the workers (var.load_balancer): TCP 80 and 443 pass through, so
# cert-manager keeps issuing the certificates inside the cluster. It holds the Elastic IP of the environment.

locals {
  lb_ports   = var.load_balancer ? toset(["80", "443"]) : toset([])
  lb_workers = { for pair in setproduct(local.lb_ports, range(1, var.node_count)) : "${pair[0]}-node-${pair[1]}" => { port = pair[0], node = pair[1] } }
}

resource "aws_security_group" "nlb" {
  count       = var.load_balancer ? 1 : 0
  name        = "${var.name}-nlb"
  description = "Yawar load balancer"
  vpc_id      = aws_vpc.this.id
  tags        = { Name = "${var.name}-nlb" }
}

resource "aws_vpc_security_group_ingress_rule" "nlb_web" {
  for_each          = local.lb_ports
  security_group_id = aws_security_group.nlb[0].id
  cidr_ipv4         = "0.0.0.0/0"
  ip_protocol       = "tcp"
  from_port         = tonumber(each.value)
  to_port           = tonumber(each.value)
}

resource "aws_vpc_security_group_egress_rule" "nlb_to_nodes" {
  for_each                     = local.lb_ports
  security_group_id            = aws_security_group.nlb[0].id
  referenced_security_group_id = aws_security_group.nodes.id
  ip_protocol                  = "tcp"
  from_port                    = tonumber(each.value)
  to_port                      = tonumber(each.value)
}

# An NLB with Elastic IPs needs one per zone: the extra zones get their own.
resource "aws_eip" "lb_extra" {
  count  = var.load_balancer ? var.availability_zones - 1 : 0
  domain = "vpc"
  tags   = { Name = "${var.name}-nlb-${count.index + 1}" }
}

resource "aws_lb" "this" {
  count              = var.load_balancer ? 1 : 0
  name               = "${var.name}-nlb"
  load_balancer_type = "network"
  internal           = false
  security_groups    = [aws_security_group.nlb[0].id]

  # One public subnet per zone; the first holds the Elastic IP of the environment (the public host name).
  dynamic "subnet_mapping" {
    for_each = aws_subnet.public
    content {
      subnet_id     = subnet_mapping.value.id
      allocation_id = subnet_mapping.key == 0 ? aws_eip.this.id : aws_eip.lb_extra[subnet_mapping.key - 1].id
    }
  }
  enable_cross_zone_load_balancing = true # the address of the first zone also reaches the workers of the second

  tags = { Name = "${var.name}-nlb" }

  lifecycle {
    precondition {
      condition     = var.node_count >= 2
      error_message = "The load balancer targets the workers: node_count must be at least 2."
    }
  }

  depends_on = [aws_internet_gateway.this]
}

# The targets see the load balancer as the client and read the real address from the PROXY protocol header. With the
# client address preserved instead, a pod calling the public URL (the self-check of cert-manager) could be sent back
# to its own node, and that connection never completes.
resource "aws_lb_target_group" "web" {
  for_each             = local.lb_ports
  name                 = "${var.name}-${each.value}"
  port                 = tonumber(each.value)
  protocol             = "TCP"
  vpc_id               = aws_vpc.this.id
  target_type          = "instance"
  preserve_client_ip   = false
  proxy_protocol_v2    = true
  deregistration_delay = 30

  health_check {
    protocol            = "TCP"
    port                = "traffic-port"
    interval            = 10
    healthy_threshold   = 2
    unhealthy_threshold = 2
  }
}

resource "aws_lb_listener" "web" {
  for_each          = local.lb_ports
  load_balancer_arn = aws_lb.this[0].arn
  port              = tonumber(each.value)
  protocol          = "TCP"

  default_action {
    type             = "forward"
    target_group_arn = aws_lb_target_group.web[each.value].arn
  }
}

resource "aws_lb_target_group_attachment" "worker" {
  for_each         = local.lb_workers
  target_group_arn = aws_lb_target_group.web[each.value.port].arn
  target_id        = aws_instance.node[each.value.node].id
  port             = tonumber(each.value.port)
}
