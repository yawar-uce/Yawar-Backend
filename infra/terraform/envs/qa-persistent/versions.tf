terraform {
  required_version = ">= 1.11"
  required_providers {
    aws = { source = "hashicorp/aws", version = "~> 6.0" }
  }
  # bucket and region come from "terraform init -backend-config=..." (../../bootstrap-state.sh): the bucket of ../qa,
  # another key. This state is never destroyed.
  backend "s3" {
    key          = "yawar/qa-persistent/terraform.tfstate"
    encrypt      = true
    use_lockfile = true
  }
}

# The same tags as ../qa: the resources adopted from that state keep theirs.
provider "aws" {
  region = var.region
  default_tags {
    tags = { Project = "yawar", Environment = "qa", ManagedBy = "terraform" }
  }
}
