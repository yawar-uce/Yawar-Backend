#!/usr/bin/env bash
# REPLACES the databases of an environment with a backup of make db-backup (YAW-245), for example after moving to a new
# AWS account. The file travels encrypted through the private downloads bucket and is deleted from it.
#
# Usage: make db-restore ENV=qa|production FILE=backups/<file> [AWS_PROFILE=default]
# Env: BACKUP_PASSPHRASE (otherwise asked), CONFIRM=<env> (otherwise asked). Needs `gh`, the lab credentials of the
# account and the environment already deployed with its DONORS_BLOOD_TYPE_KEY.
#      ONLY=tls restores only the TLS certificate of the public host (YAW-358; no database is touched) and PUBLIC_URL
#      tells its host when the environment has no Ingress yet.
#      RESET_STAFF_ACCOUNTS=1 (YAW-359): only for a backup without the directory restored into an environment created
#      again; the staff accounts of the old directory are removed from Keycloak. Without it that restore is refused.
set -euo pipefail
# shellcheck source=.github/scripts/db-common.sh
. "$(dirname "$0")/db-common.sh"

env=${ENV:-}
case $env in qa | production) ;; *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;; esac
file=${FILE:-}
[ -f "$file" ] || { echo "FILE must be a backup of make db-backup, e.g. FILE=backups/qa-<time>.tar.gpg" >&2; exit 2; }
[ -f "$file.sha256" ] || { echo "$file.sha256 is missing: the file cannot be checked." >&2; exit 2; }
if [ "$(sha256sum "$file" | cut -d' ' -f1)" != "$(cut -d' ' -f1 "$file.sha256")" ]; then
  echo "$file does not match its SHA-256: damaged or changed. Nothing was done." >&2
  exit 1
fi
names=$(gh secret list --env "$env" --repo yawar-uce/Yawar-Backend --json name --jq '.[].name')
if ! grep -qx DONORS_BLOOD_TYPE_KEY <<<"$names"; then
  echo "The environment '$env' has no DONORS_BLOOD_TYPE_KEY: the restored blood types could not be read. Nothing was done." >&2
  exit 1
fi

db_target
db_passphrase
target="$env, DB_MODE=$DB_MODE, host $(db_target_host)"
echo "Target: $target"
confirm=${CONFIRM:-}
if [ -z "$confirm" ]; then
  [ -t 0 ] || { echo "Set CONFIRM=$env to replace its databases." >&2; exit 2; }
  read -rp "This REPLACES the databases of $target with $(basename "$file"). Type $env to continue: " confirm
fi
[ "$confirm" = "$env" ] || { echo "Not confirmed: nothing was done." >&2; exit 1; }

object=backups/restore-$(basename "$file")
parameter=/yawar/$env/backup-passphrase
cleanup() {
  aws ssm delete-parameter --name "$parameter" >/dev/null 2>&1 || true
  remove_object "$bucket" "$object" || echo "WARNING: delete s3://$bucket/$object (encrypted) by hand." >&2
}
trap cleanup EXIT

aws s3 cp --only-show-errors "$file" "s3://$bucket/$object"
put_passphrase "$parameter"
"$repo_root/deploy/aws/ssm-run.sh" "$instance" "$repo_root/deploy/aws/node-db-restore.sh" \
  "ENVIRONMENT=$env" "BUCKET=$bucket" "OBJECT=$object" "PASSPHRASE_PARAMETER=$parameter" "DB_MODE=$DB_MODE" \
  "ONLY=${ONLY:-}" "PUBLIC_URL=${PUBLIC_URL:-}" "RESET_STAFF_ACCOUNTS=${RESET_STAFF_ACCOUNTS:-}"
[ "${ONLY:-}" != tls ] || exit 0

echo "Restore finished. Deploy again so Keycloak gets the addresses of this account:"
echo "  gh workflow run deploy.yml --ref $env --repo yawar-uce/Yawar-Backend"
