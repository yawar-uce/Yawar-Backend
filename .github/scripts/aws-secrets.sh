#!/usr/bin/env bash
# Copies the AWS Academy lab credentials of the current session into the secrets of one GitHub environment (YAW-16):
# qa (AWS account A) in the backend and frontend repositories, production (account B) in the backend repository. The
# lab changes them every session. Values are never printed nor passed as command arguments.
#
# Usage: make aws-secrets [ENV=qa|production] [AWS_PROFILE=default]
# Needs: the lab credentials of that account in ~/.aws/credentials and `gh` signed in with admin access.
set -euo pipefail

profile=${AWS_PROFILE:-default}
env=${ENV:-qa}
case $env in
  qa) repos=(yawar-uce/Yawar-Backend yawar-uce/Yawar-Frontend) ;;
  production) repos=(yawar-uce/Yawar-Backend) ;;
  *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;;
esac

if ! aws sts get-caller-identity --profile "$profile" >/dev/null; then
  echo "The credentials of the AWS profile '$profile' are invalid or expired: copy the new ones from the lab (AWS Details)." >&2
  exit 1
fi

for key in aws_access_key_id aws_secret_access_key aws_session_token; do
  if ! value=$(aws configure get "$key" --profile "$profile"); then
    echo "The AWS profile '$profile' has no $key." >&2
    exit 1
  fi
  for repo in "${repos[@]}"; do
    printf '%s' "$value" | gh secret set "${key^^}" --env "$env" --repo "$repo"
  done
done
echo "AWS credentials of profile '$profile' stored in the environment '$env' of: ${repos[*]}"
