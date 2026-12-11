terraform {
  required_version = ">= 1.11" # S3 state locking without DynamoDB
  required_providers {
    aws    = { source = "hashicorp/aws", version = "~> 6.0" }
    random = { source = "hashicorp/random", version = "~> 3.6" }
  }
}
