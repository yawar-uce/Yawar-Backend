#!/usr/bin/env bash
# Makes an encrypted backup of the databases of an environment (YAW-245). The node encrypts it with your passphrase
# before it leaves; it travels through the private downloads bucket.
#
# STORE=download (default): the backup is downloaded to backups/ and deleted from the bucket.
# STORE=bucket (YAW-360): the backup stays in the bucket as backups/<env>/<env>-<UTC time>.tar.gpg with its SHA-256 next
#   to it (<name>.sha256), and only the latest BACKUP_KEEP (5) are kept. Nothing is asked: the passphrase comes from
#   BACKUP_PASSPHRASE. The object is read back and compared with the checksum of the node; an older backup is removed
#   only after that. This is what the shutdown of an environment runs; make db-restore FILE=latest restores it.
#
# Usage: make db-backup ENV=qa|production [STORE=bucket] [AWS_PROFILE=default]
# Env: BACKUP_PASSPHRASE (asked when STORE=download and it is not set), BACKUP_DIR (default backups/, ignored by git),
#      BACKUP_KEEP. Needs the lab credentials of the account and the lab running.
set -euo pipefail
# shellcheck source=.github/scripts/db-common.sh
. "$(dirname "$0")/db-common.sh"

store=${STORE:-download}
case $store in download | bucket) ;; *) echo "STORE must be download or bucket, not '$store'." >&2; exit 2 ;; esac
keep=${BACKUP_KEEP:-5}
[[ $keep =~ ^[1-9][0-9]*$ ]] || { echo "BACKUP_KEEP must be a number from 1, not '$keep'." >&2; exit 2; }
if [ "$store" = bucket ] && [ -z "${BACKUP_PASSPHRASE:-}" ]; then
  echo "Set BACKUP_PASSPHRASE: with STORE=bucket nothing is asked." >&2
  exit 2
fi

db_target
db_passphrase confirm

dir=${BACKUP_DIR:-$repo_root/backups}
name=$env-$(date -u +%Y%m%dT%H%M%SZ).tar.gpg
object=backups/$name
if [ "$store" = bucket ]; then object=backups/$env/$name; fi
parameter=/yawar/$env/backup-passphrase
log=$(mktemp)
kept=no # a backup that was not verified is not left in the bucket: it would pass for the latest one
cleanup() {
  rm -f "$log"
  aws ssm delete-parameter --name "$parameter" >/dev/null 2>&1 || true
  if [ "$kept" != yes ]; then
    remove_object "$bucket" "$object" || echo "WARNING: delete s3://$bucket/$object (encrypted) by hand." >&2
  fi
}
trap cleanup EXIT

put_passphrase "$parameter"
"$repo_root/deploy/aws/ssm-run.sh" "$instance" "$repo_root/deploy/aws/node-db-backup.sh" \
  "ENVIRONMENT=$env" "BUCKET=$bucket" "OBJECT=$object" "PASSPHRASE_PARAMETER=$parameter" "DB_MODE=$DB_MODE" | tee "$log"
expected=$(sed -n 's/^SHA256 \([0-9a-f]\{64\}\)$/\1/p' "$log")
[ -n "$expected" ] || { echo "The node reported no checksum." >&2; exit 1; }

if [ "$store" = bucket ]; then
  actual=$(object_sha256 "$object") || { echo "s3://$bucket/$object could not be read back: it is not kept." >&2; exit 1; }
  if [ "$actual" != "$expected" ]; then
    echo "s3://$bucket/$object does not match the checksum of the node: it is not kept, and no older backup was removed." >&2
    exit 1
  fi
  printf '%s  %s\n' "$expected" "$name" | aws s3 cp --only-show-errors - "s3://$bucket/$object.sha256"
  kept=yes
  echo "Backup kept: s3://$bucket/$object (SHA-256 verified in the bucket). Without the passphrase it cannot be read."
  # A name, not a secret: a deployment that finds the bucket empty must know that this environment had a backup (YAW-364).
  aws ssm put-parameter --name "/yawar/$env/backups/latest" --type String --overwrite --value "$object" >/dev/null ||
    echo "WARNING: the backup could not be recorded in SSM (/yawar/$env/backups/latest)." >&2
  # Only now, with the new one in the bucket and verified, the oldest ones go.
  if ! all=$(kept_backups); then
    echo "WARNING: the backups of s3://$bucket/backups/$env/ could not be listed: no older backup was removed." >&2
    exit 0
  fi
  total=$(grep -c . <<<"$all" || true)
  removed=0
  while IFS= read -r old; do
    [ -n "$old" ] && [ "$old" != "$object" ] || continue
    if remove_object "$bucket" "$old" && remove_object "$bucket" "$old.sha256"; then
      removed=$((removed + 1))
    else
      echo "WARNING: s3://$bucket/$old could not be removed." >&2
    fi
  done < <(head -n "$((total > keep ? total - keep : 0))" <<<"$all")
  echo "Backups of $env in the bucket: $((total - removed)) (the latest $keep are kept, $removed older removed)."
  exit 0
fi

mkdir -p "$dir"
(umask 077 && curl -fsS -o "$dir/$name" "$(aws s3 presign "s3://$bucket/$object" --expires-in 300)")
if [ "$(sha256sum "$dir/$name" | cut -d' ' -f1)" != "$expected" ]; then
  rm -f "$dir/$name"
  echo "The downloaded file does not match the checksum of the node: removed." >&2
  exit 1
fi
(cd "$dir" && sha256sum "$name" >"$name.sha256")
echo "Backup saved: $dir/$name (and $name.sha256). Without the passphrase it cannot be read."
