#!/usr/bin/env bash
# Downloads an encrypted backup of the databases of an environment to backups/ (YAW-245). The node encrypts it with
# your passphrase before it leaves; it travels through the private downloads bucket and is deleted from it.
#
# Usage: make db-backup ENV=qa|production [AWS_PROFILE=default]      Env: BACKUP_PASSPHRASE (otherwise asked),
#        BACKUP_DIR (default backups/, ignored by git). Needs the lab credentials of the account and the lab running.
set -euo pipefail
# shellcheck source=.github/scripts/db-common.sh
. "$(dirname "$0")/db-common.sh"

db_target
db_passphrase confirm

dir=${BACKUP_DIR:-$repo_root/backups}
name=$env-$(date -u +%Y%m%dT%H%M%SZ).tar.gpg
object=backups/$name
parameter=/yawar/$env/backup-passphrase
log=$(mktemp)
cleanup() {
  rm -f "$log"
  aws ssm delete-parameter --name "$parameter" >/dev/null 2>&1 || true
  remove_object "$bucket" "$object" || echo "WARNING: delete s3://$bucket/$object (encrypted) by hand." >&2
}
trap cleanup EXIT

put_passphrase "$parameter"
"$repo_root/deploy/aws/ssm-run.sh" "$instance" "$repo_root/deploy/aws/node-db-backup.sh" \
  "ENVIRONMENT=$env" "BUCKET=$bucket" "OBJECT=$object" "PASSPHRASE_PARAMETER=$parameter" "DB_MODE=$DB_MODE" | tee "$log"
expected=$(sed -n 's/^SHA256 \([0-9a-f]\{64\}\)$/\1/p' "$log")
[ -n "$expected" ] || { echo "The node reported no checksum." >&2; exit 1; }

mkdir -p "$dir"
(umask 077 && curl -fsS -o "$dir/$name" "$(aws s3 presign "s3://$bucket/$object" --expires-in 300)")
if [ "$(sha256sum "$dir/$name" | cut -d' ' -f1)" != "$expected" ]; then
  rm -f "$dir/$name"
  echo "The downloaded file does not match the checksum of the node: removed." >&2
  exit 1
fi
(cd "$dir" && sha256sum "$name" >"$name.sha256")
echo "Backup saved: $dir/$name (and $name.sha256). Without the passphrase it cannot be read."
