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

if out=$(aws s3api head-bucket --bucket "$bucket" --region "$region" 2>&1); then
  echo "state bucket $bucket exists" >&2
else
  case $out in
    *404*) ;;
    *) echo "cannot access the state bucket $bucket: $out" >&2; exit 1 ;;
  esac
  location=()
  if [ "$region" != us-east-1 ]; then
    location=(--create-bucket-configuration "LocationConstraint=$region")
  fi
  aws s3api create-bucket --bucket "$bucket" --region "$region" "${location[@]}" >/dev/null
  echo "state bucket $bucket created" >&2
fi
# Applied on every run, so an interrupted first run is repaired.
aws s3api put-public-access-block --bucket "$bucket" --region "$region" --public-access-block-configuration \
  BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
aws s3api put-bucket-versioning --bucket "$bucket" --region "$region" --versioning-configuration Status=Enabled
aws s3api put-bucket-encryption --bucket "$bucket" --region "$region" \
  --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
echo "$bucket"
