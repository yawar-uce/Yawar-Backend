#!/usr/bin/env bash
# Creates the S3 bucket of the Terraform state of one environment if it does not exist (versioned, encrypted,
# private) and prints its name. Run by CI before "terraform init".
#
# Usage: bootstrap-state.sh <qa|production>      Env: AWS_REGION (default us-east-1) and the AWS credentials.
set -euo pipefail

env=${1:-}
case $env in qa | production) ;; *) echo "usage: $0 <qa|production>" >&2; exit 2 ;; esac
region=${AWS_REGION:-us-east-1}
account=$(aws sts get-caller-identity --query Account --output text)
bucket="yawar-tfstate-$env-$account"

# shellcheck source=s3-bucket.sh
. "$(dirname "$0")/s3-bucket.sh"
ensure_bucket "$bucket" "$region"
echo "$bucket"
