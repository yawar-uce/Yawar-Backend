#!/usr/bin/env bash
# ensure_bucket <name> <region>: creates the S3 bucket if it does not exist and makes it private, versioned and
# encrypted. Sourced by bootstrap-state.sh and bootstrap-downloads.sh.
# The buckets are not Terraform resources: aws_s3_bucket always reads the Object Lock configuration, which the
# service control policy of AWS Academy denies.
ensure_bucket() {
  local bucket=$1 region=$2 out
  local location=()
  if out=$(aws s3api head-bucket --bucket "$bucket" --region "$region" 2>&1); then
    echo "bucket $bucket exists" >&2
  else
    case $out in
      *404*) ;;
      *) echo "cannot access the bucket $bucket: $out" >&2; return 1 ;;
    esac
    if [ "$region" != us-east-1 ]; then
      location=(--create-bucket-configuration "LocationConstraint=$region")
    fi
    aws s3api create-bucket --bucket "$bucket" --region "$region" "${location[@]}" >/dev/null
    echo "bucket $bucket created" >&2
  fi
  # Applied on every run, so an interrupted first run is repaired.
  aws s3api put-public-access-block --bucket "$bucket" --region "$region" --public-access-block-configuration \
    BlockPublicAcls=true,IgnorePublicAcls=true,BlockPublicPolicy=true,RestrictPublicBuckets=true
  aws s3api put-bucket-versioning --bucket "$bucket" --region "$region" --versioning-configuration Status=Enabled
  aws s3api put-bucket-encryption --bucket "$bucket" --region "$region" \
    --server-side-encryption-configuration '{"Rules":[{"ApplyServerSideEncryptionByDefault":{"SSEAlgorithm":"AES256"}}]}'
}
