# Persistent stack of production (YAW-350): what must survive "terraform destroy" of ../production between lab
# sessions. That root is the ephemeral one: it reads the addresses declared here by their Name tag and only associates
# them.
#   - one Elastic IP per load balancer zone: the public host name and the DNS records point to them;
#   - the Elastic IP of the bastion: a fixed SSH entry and a fixed outbound address of the private nodes (it is their NAT);
#   - the ECR repositories yawar/*: the images promoted from qa.
# Nothing here costs while the environment is down, except the addresses (about 0.005 USD per hour each).

variable "region" {
  type    = string
  default = "us-east-1"
}

variable "ecr_repositories" {
  type    = set(string)
  default = ["config-server", "discovery-service", "api-gateway", "ms-donors", "ms-appointments", "ms-inventory", "ms-distribution", "ms-cold-chain", "coldchain-simulator", "samba-ad", "web"]
}

# What already exists in the account is adopted, not created again, so the addresses and the images stay: the
# resources that ../production created (the one-time migration, docs/DEPLOYMENT.md) or the ones of a lost state.
# deploy.yml fills both variables on every deployment (.github/scripts/persistent-stack.sh); an import of what the
# state holds does nothing. Empty in a new account: everything is created.
variable "import_eip_allocation_ids" {
  type        = map(string)
  default     = {}
  description = "Existing Elastic IPs to adopt: key of local.elastic_ips => allocation id, e.g. { \"public-0\" = \"eipalloc-0abc...\", \"public-1\" = \"eipalloc-0def...\" }."
  validation {
    condition     = alltrue([for key, id in var.import_eip_allocation_ids : contains(keys(local.elastic_ips), key)])
    error_message = "production has three Elastic IPs: public-0 and public-1 (the load balancer zones) and bastion."
  }
  validation {
    condition     = alltrue([for key, id in var.import_eip_allocation_ids : can(regex("^eipalloc-[0-9a-f]+$", id))])
    error_message = "An Elastic IP is imported by its allocation id (eipalloc-...), not by its address."
  }
}

variable "import_ecr_repositories" {
  type        = set(string)
  default     = []
  description = "Names (without yawar/) of the repositories that already exist in the account. The ones of ecr_repositories are adopted; any other is ignored."
}

locals {
  name = "yawar-production"
  # key => Name tag. The tags are the ones ../../modules/yawar-k8s gave them: it looks the addresses up by them.
  elastic_ips = {
    "public-0" = local.name            # load balancer, first zone: the sslip.io name comes from it
    "public-1" = "${local.name}-nlb-1" # load balancer, second zone
    "bastion"  = "${local.name}-bastion"
  }
}

resource "aws_eip" "this" {
  for_each = local.elastic_ips
  domain   = "vpc"
  tags     = { Name = each.value }

  lifecycle {
    prevent_destroy = true
  }
}

# Images are published by CI with the commit SHA as tag.
resource "aws_ecr_repository" "this" {
  for_each             = var.ecr_repositories
  name                 = "yawar/${each.value}"
  image_tag_mutability = "IMMUTABLE"
  image_scanning_configuration {
    scan_on_push = true
  }

  lifecycle {
    prevent_destroy = true
  }
}

resource "aws_ecr_lifecycle_policy" "this" {
  for_each   = aws_ecr_repository.this
  repository = each.value.name
  policy = jsonencode({
    rules = [{
      rulePriority = 1
      description  = "keep the last 20 images"
      selection    = { tagStatus = "any", countType = "imageCountMoreThan", countNumber = 20 }
      action       = { type = "expire" }
    }]
  })
}

import {
  for_each = var.import_eip_allocation_ids
  to       = aws_eip.this[each.key]
  id       = each.value
}

# The lifecycle policy is not imported: applying it over the one that exists overwrites it with the same rules.
import {
  for_each = setintersection(var.import_ecr_repositories, var.ecr_repositories)
  to       = aws_ecr_repository.this[each.value]
  id       = "yawar/${each.value}"
}

output "elastic_ips" {
  description = "key => allocation id and address of every Elastic IP of the environment."
  value       = { for key, address in aws_eip.this : key => { allocation_id = address.id, public_ip = address.public_ip } }
}

output "ecr_repositories" {
  value = sort([for r in aws_ecr_repository.this : r.name])
}
