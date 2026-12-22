#!/usr/bin/env bash
# REPLACES the databases of an environment with a backup of make db-backup (YAW-245), for example after moving to a new
# AWS account. The file travels encrypted through the private downloads bucket and is deleted from it.
#
# Usage: make db-restore ENV=qa|production FILE=backups/<file> [AWS_PROFILE=default]
#        make db-restore ENV=qa|production FILE=latest      the latest backup kept in the bucket (make db-backup
#        STORE=bucket, YAW-360): the one with the latest UTC time in its name. Its SHA-256 (<name>.sha256, next to it) is
#        checked on the node before anything changes; it stays in the bucket. Exit status 3: the bucket holds no backup
#        of the environment (a first deployment).
# Env: BACKUP_PASSPHRASE (otherwise asked), CONFIRM=<env> (otherwise asked). Needs `gh`, the lab credentials of the
# account and the environment already deployed with its DONORS_BLOOD_TYPE_KEY.
#      ONLY=tls restores only the TLS certificate of the public host (YAW-358; no database is touched) and PUBLIC_URL
#      tells its host when the environment has no Ingress yet.
#      SKIP_BLOOD_KEY_CHECK=1: the caller has checked DONORS_BLOOD_TYPE_KEY itself (deploy.yml, whose token cannot list
#      the secrets of the environment; YAW-364).
#      RESET_STAFF_ACCOUNTS=1 (YAW-359): only for a backup without the directory restored into an environment created
#      again; the staff accounts of the old directory are removed from Keycloak. Without it that restore is refused.
set -euo pipefail
# shellcheck source=.github/scripts/db-common.sh
. "$(dirname "$0")/db-common.sh"

env=${ENV:-}
case $env in qa | production) ;; *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;; esac
file=${FILE:-}
if [ "$file" != latest ]; then
  [ -f "$file" ] || { echo "FILE must be a backup of make db-backup, e.g. FILE=backups/qa-<time>.tar.gpg, or FILE=latest" >&2; exit 2; }
  [ -f "$file.sha256" ] || { echo "$file.sha256 is missing: the file cannot be checked." >&2; exit 2; }
  if [ "$(sha256sum "$file" | cut -d' ' -f1)" != "$(cut -d' ' -f1 "$file.sha256")" ]; then
    echo "$file does not match its SHA-256: damaged or changed. Nothing was done." >&2
    exit 1
  fi
fi
if [ "${SKIP_BLOOD_KEY_CHECK:-}" != 1 ]; then
  names=$(gh secret list --env "$env" --repo yawar-uce/Yawar-Backend --json name --jq '.[].name')
  if ! grep -qx DONORS_BLOOD_TYPE_KEY <<<"$names"; then
    echo "The environment '$env' has no DONORS_BLOOD_TYPE_KEY: the restored blood types could not be read. Nothing was done." >&2
    exit 1
  fi
fi

db_target
if [ "$file" = latest ]; then
  object=$(kept_backups | tail -n1)
  if [ -z "$object" ]; then
    echo "There is no backup of $env in s3://$bucket/backups/$env/ (make db-backup ENV=$env STORE=bucket makes one). Nothing was done." >&2
    exit 3
  fi
  expected=$(aws s3 cp --only-show-errors "s3://$bucket/$object.sha256" - 2>/dev/null | cut -d' ' -f1 || true)
  if ! [[ $expected =~ ^[0-9a-f]{64}$ ]]; then
    echo "s3://$bucket/$object has no SHA-256 next to it ($(basename "$object").sha256): it cannot be checked. Nothing was done." >&2
    exit 1
  fi
  what="s3://$bucket/$object"
else
  object=backups/restore-$(basename "$file")
  expected=$(cut -d' ' -f1 "$file.sha256")
  what=$(basename "$file")
fi
db_passphrase
target="$env, DB_MODE=$DB_MODE, host $(db_target_host)"
echo "Target: $target"
echo "Backup: $what"
confirm=${CONFIRM:-}
if [ -z "$confirm" ]; then
  [ -t 0 ] || { echo "Set CONFIRM=$env to replace its databases." >&2; exit 2; }
  read -rp "This REPLACES the databases of $target with $what. Type $env to continue: " confirm
fi
[ "$confirm" = "$env" ] || { echo "Not confirmed: nothing was done." >&2; exit 1; }

parameter=/yawar/$env/backup-passphrase
cleanup() {
  aws ssm delete-parameter --name "$parameter" >/dev/null 2>&1 || true
  # A backup kept in the bucket stays there; the copy of a file of the PC is removed.
  [ "$file" = latest ] || remove_object "$bucket" "$object" || echo "WARNING: delete s3://$bucket/$object (encrypted) by hand." >&2
}
trap cleanup EXIT

[ "$file" = latest ] || aws s3 cp --only-show-errors "$file" "s3://$bucket/$object"
put_passphrase "$parameter"
"$repo_root/deploy/aws/ssm-run.sh" "$instance" "$repo_root/deploy/aws/node-db-restore.sh" \
  "ENVIRONMENT=$env" "BUCKET=$bucket" "OBJECT=$object" "PASSPHRASE_PARAMETER=$parameter" "DB_MODE=$DB_MODE" \
  "EXPECTED_SHA256=$expected" "ONLY=${ONLY:-}" "PUBLIC_URL=${PUBLIC_URL:-}" "RESET_STAFF_ACCOUNTS=${RESET_STAFF_ACCOUNTS:-}"
[ "${ONLY:-}" != tls ] || exit 0

echo "Restore finished. Deploy again so Keycloak gets the addresses of this account:"
echo "  gh workflow run deploy.yml --ref $env --repo yawar-uce/Yawar-Backend"
