variable "name" {
  type        = string
  description = "Prefix of every resource and of the public host, e.g. yawar-qa."
}

variable "node_count" {
  type        = number
  description = "Kubernetes nodes: the first one is the control plane (it holds the Elastic IP), the rest are workers."
  validation {
    condition     = var.node_count >= 1 && var.node_count <= 8
    error_message = "node_count must be between 1 and 8 (the lab allows 9 instances, one may be the bastion)."
  }
}

variable "service_nodes" {
  type        = list(object({ name = string, instance_type = string }))
  default     = []
  description = "Extra workers after the node_count nodes, one per microservice. The deployment labels and taints them with their name."
  validation {
    condition     = alltrue([for n in var.service_nodes : can(regex("\\.(nano|micro|small|medium|large)$", n.instance_type))])
    error_message = "AWS Academy allows EC2 instances up to size large."
  }
  validation {
    condition     = length(var.service_nodes) <= 6
    error_message = "At most 6 service nodes: the lab allows 9 instances."
  }
}

variable "instance_type" {
  type    = string
  default = "t3.large"
  validation {
    condition     = can(regex("\\.(nano|micro|small|medium|large)$", var.instance_type))
    error_message = "AWS Academy allows EC2 instances up to size large."
  }
}

variable "admin_cidr" {
  type        = string
  description = "The only address allowed to use SSH, as x.x.x.x/32 (your public IP)."
  validation {
    condition     = can(cidrhost(var.admin_cidr, 0)) && endswith(var.admin_cidr, "/32")
    error_message = "admin_cidr must be a single address, x.x.x.x/32."
  }
}

variable "bastion" {
  type        = bool
  default     = false
  description = "SSH to the nodes only through a bastion instance."
}

variable "bastion_elastic_ip" {
  type        = bool
  default     = false
  description = "The bastion takes the Elastic IP named <name>-bastion, which the persistent root of the environment owns."
  validation {
    condition     = !var.bastion_elastic_ip || var.bastion
    error_message = "bastion_elastic_ip needs bastion = true."
  }
}

variable "key_name" {
  type        = string
  default     = "vockey" # key pair provided by the lab in us-east-1
  description = "Existing EC2 key pair for SSH."
}

variable "instance_profile" {
  type    = string
  default = "LabInstanceProfile" # the lab does not allow creating IAM roles
}

variable "root_volume_gb" {
  type    = number
  default = 40
}

variable "downloads_bucket" {
  type        = string
  description = "Existing private S3 bucket of the downloads, created by ../../bootstrap-downloads.sh (not by Terraform)."
}

variable "load_balancer" {
  type        = bool
  default     = false
  description = "Network Load Balancer on TCP 80/443 in front of the workers; the Elastic IP moves to it."
}

variable "public_host" {
  type        = string
  default     = ""
  description = "Domain whose DNS A record points to the Elastic IP. Empty: the sslip.io name of that address."
  validation {
    condition     = var.public_host == "" || can(regex("^([a-z0-9]([a-z0-9-]*[a-z0-9])?\\.)+[a-z]{2,}$", var.public_host))
    error_message = "public_host is a host name in lower case, such as yawar.example.org (no https://, no path)."
  }
}

variable "vpc_cidr" {
  type        = string
  default     = "10.0.0.0/16"
  description = "Address range of the VPC of the environment (a /16). qa 10.0.0.0/16, production 10.20.0.0/16."
  validation {
    condition     = can(cidrhost(var.vpc_cidr, 0)) && endswith(var.vpc_cidr, "/16")
    error_message = "vpc_cidr must be a /16 range, such as 10.20.0.0/16."
  }
}

variable "availability_zones" {
  type        = number
  default     = 1
  description = "Zones with a public (and, with private_nodes, a private) subnet. The nodes alternate between them."
  validation {
    condition     = var.availability_zones >= 1 && var.availability_zones <= 2
    error_message = "availability_zones is 1 (qa) or 2 (production)."
  }
}

variable "private_nodes" {
  type        = bool
  default     = false
  description = "Nodes in private subnets, reachable only through the load balancer and the bastion, which is also their NAT."
  validation {
    condition     = !var.private_nodes || (var.bastion && var.load_balancer)
    error_message = "private_nodes needs bastion = true (the NAT) and load_balancer = true (the only public entry)."
  }
}

variable "bastion_instance_type" {
  type        = string
  default     = "t3.micro"
  description = "Size of the bastion (and NAT instance with private_nodes)."
  validation {
    condition     = can(regex("\\.(nano|micro|small|medium|large)$", var.bastion_instance_type))
    error_message = "AWS Academy allows EC2 instances up to size large."
  }
}
