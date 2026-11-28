#!/usr/bin/env bash
# Copies the AWS Academy lab credentials of the current session into the GitHub environment secrets used by the
# `publish` job of ci.yml (YAW-16). The lab changes them every session. Values are never printed nor passed as
# command arguments.
#
# Usage: make aws-secrets [AWS_ENVS="dev qa"] [AWS_PROFILE=default]
# Needs: the lab credentials in ~/.aws/credentials and `gh` signed in with admin access to the repository.
set -euo pipefail

profile=${AWS_PROFILE:-default}
read -ra envs <<<"${AWS_ENVS:-dev qa}"

if ! aws sts get-caller-identity --profile "$profile" >/dev/null; then
  echo "The credentials of the AWS profile '$profile' are invalid or expired: copy the new ones from the lab (AWS Details)." >&2
  exit 1
fi

for key in aws_access_key_id aws_secret_access_key aws_session_token; do
  if ! value=$(aws configure get "$key" --profile "$profile"); then
    echo "The AWS profile '$profile' has no $key." >&2
    exit 1
  fi
  for env in "${envs[@]}"; do
    printf '%s' "$value" | gh secret set "${key^^}" --env "$env"
  done
done
