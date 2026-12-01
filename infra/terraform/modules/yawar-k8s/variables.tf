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

variable "ecr_repositories" {
  type    = set(string)
  default = ["config-server", "discovery-service", "api-gateway", "ms-donors", "samba-ad", "web"]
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
