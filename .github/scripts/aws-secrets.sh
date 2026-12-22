#!/usr/bin/env bash
# Copies the AWS Academy lab credentials of the current session into the secrets of one GitHub environment (YAW-16):
# qa (AWS account A) in the backend and frontend repositories, production (account B) in the backend repository. The
# lab changes them every session. Values are never printed nor passed as command arguments.
#
# Then it starts the deploy workflow on the branch of that environment (YAW-231): a new lab session, or a new
# PUBLIC_HOST, only needs this command. production still waits for the professor's approval of its environment.
#
# Usage: make aws-secrets [ENV=qa|production] [AWS_PROFILE=<name>] [DEPLOY=0] [DATA=backup|seed]
#   DEPLOY=0          credentials only.
#   DATA=backup|seed  (YAW-365) the input "data" of the deployment: where a cluster that was just created gets its
#                     data. backup: its latest backup (what the deployment does without it). seed: the seed data, qa only.
#   AWS_PROFILE       (YAW-365) the profile of ~/.aws/credentials. Without it: the profile named like ENV if there is
#                     one, otherwise default. Keep one named profile per lab account (qa, production).
# Before any secret is written the AWS account of the profile is compared with the variable AWS_ACCOUNT_ID of the GitHub
# environment: another account stops it. Without the variable it prints the account and how to set it, and goes on.
# Needs: the lab credentials of that account in ~/.aws/credentials and `gh` signed in with admin access.
set -euo pipefail
# shellcheck source=.github/scripts/aws-account.sh
. "$(dirname "$0")/aws-account.sh"

env=${ENV:-qa}
case $env in
  qa) repos=("$backend_repo" yawar-uce/Yawar-Frontend) ;;
  production) repos=("$backend_repo") ;;
  *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;;
esac
data=${DATA:-}
case $data in
  "" | backup) ;;
  seed)
    if [ "$env" != qa ]; then
      echo "data=seed is only for qa: $env always starts on its latest backup. Nothing was written." >&2
      exit 2
    fi ;;
  *) echo "DATA must be backup or seed, not '$data'. Nothing was written." >&2; exit 2 ;;
esac
if [ -n "$data" ] && [ "${DEPLOY:-1}" = 0 ]; then
  echo "DATA=$data is for the deployment, and DEPLOY=0 starts none. Nothing was written." >&2
  exit 2
fi

aws_profile_for "$env"
aws_account_check "$env" "Nothing was written."

for key in aws_access_key_id aws_secret_access_key aws_session_token; do
  if ! value=$(aws configure get "$key"); then
    echo "The AWS profile '$AWS_PROFILE' has no $key." >&2
    exit 1
  fi
  for repo in "${repos[@]}"; do
    printf '%s' "$value" | gh secret set "${key^^}" --env "$env" --repo "$repo"
  done
done
echo "AWS credentials of profile '$AWS_PROFILE' stored in the environment '$env' of: ${repos[*]}"

if [ "${DEPLOY:-1}" = 0 ]; then
  echo "DEPLOY=0: nothing deployed. Merge a PR to $env or run: gh workflow run deploy.yml --ref $env --repo $backend_repo"
  exit 0
fi
inputs=()
if [ -n "$data" ]; then inputs=(-f "data=$data"); fi
gh workflow run deploy.yml --ref "$env" --repo "$backend_repo" "${inputs[@]}"
echo "Deployment of $env started${data:+ with data=$data}: gh run list --workflow deploy.yml --branch $env --repo $backend_repo"
if [ "$env" = production ]; then echo "It waits for the approval of the production environment."; fi
