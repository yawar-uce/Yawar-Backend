#!/usr/bin/env bash
# Keeps the key that encrypts the blood types outside the cluster, in the secret DONORS_BLOOD_TYPE_KEY of the GitHub
# environment (YAW-245), so it survives a change of AWS account. The value is never printed nor passed as an argument.
#
#   blood-key.sh export   copies the key of the running cluster (once, for a cluster that generated its own)
#   blood-key.sh new      generates a key for an environment that holds no data yet
#
# Usage: make blood-key-export|blood-key-new ENV=qa|production [AWS_PROFILE=default]
# Needs `gh` with admin access; export also needs the lab credentials of that account and the lab running.
# An existing secret is never replaced: it may be the only copy of the key of a backup.
set -euo pipefail

action=${1:-}
env=${ENV:-}
repo=yawar-uce/Yawar-Backend
here=$(cd "$(dirname "$0")" && pwd)
case $action in export | new) ;; *) echo "usage: $0 <export|new>" >&2; exit 2 ;; esac
case $env in qa | production) ;; *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;; esac

names=$(gh secret list --env "$env" --repo "$repo" --json name --jq '.[].name')
if grep -qx DONORS_BLOOD_TYPE_KEY <<<"$names"; then
  echo "The environment '$env' already has DONORS_BLOOD_TYPE_KEY: nothing changed. A GitHub secret cannot be read" \
    "back: delete it by hand only if you are sure no data or backup was encrypted with it." >&2
  exit 1
fi

store() { gh secret set DONORS_BLOOD_TYPE_KEY --env "$env" --repo "$repo"; } # reads the value from stdin

if [ "$action" = new ]; then
  key=$(openssl rand -hex 32)
  printf '%s' "$key" | store
  echo "A new key is stored in the environment '$env'. Use it only for an environment without data."
  exit 0
fi

export AWS_PROFILE=${AWS_PROFILE:-default}
export AWS_REGION=${AWS_REGION:-us-east-1}
export AWS_DEFAULT_REGION=$AWS_REGION
if ! aws sts get-caller-identity >/dev/null; then
  echo "The credentials of the AWS profile '$AWS_PROFILE' are invalid or expired: copy the new ones from the lab." >&2
  exit 1
fi
instance=$(aws ec2 describe-instances \
  --filters "Name=tag:Name,Values=yawar-$env-node-0" Name=instance-state-name,Values=running \
  --query 'Reservations[].Instances[].InstanceId' --output text)
if [ -z "$instance" ] || [ "$instance" = None ]; then
  echo "No running node yawar-$env-node-0 in this account: start the lab (and the environment) first." >&2
  exit 1
fi

parameter=/yawar/$env/blood-key
trap 'aws ssm delete-parameter --name "$parameter" >/dev/null 2>&1 || true' EXIT
"$here/../../deploy/aws/ssm-run.sh" "$instance" "$here/../../deploy/aws/node-blood-key.sh" \
  "ENVIRONMENT=$env" "OUTPUT_PARAMETER=$parameter"
key=$(aws ssm get-parameter --name "$parameter" --with-decryption --query Parameter.Value --output text)
[ "${#key}" -ge 32 ] || { echo "The key read from the cluster is too short: nothing stored." >&2; exit 1; }
printf '%s' "$key" | store
echo "The key of the $env cluster is stored in the environment '$env'."
