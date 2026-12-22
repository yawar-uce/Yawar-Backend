#!/usr/bin/env bash
# What the runner checks when an environment is shut down (environment-down.yml, YAW-363). The node closes the ways in
# and drains the brokers (deploy/aws/node-quiesce.sh) and db-backup.sh makes the backup; this script decides whether the
# shutdown may start and whether the backup counts.
#
#   last-duration        prints how long the last shutdown of the environment took (never fails the run)
#   preflight            stops, before anything is touched, if the AWS credentials are expired, BACKUP_PASSPHRASE is
#                        missing or short, or a stable secret (YAW-355) is not in SSM: it would be lost with the cluster
#   instance             prints the id of the control-plane node
#   read-backup <log>    reads the object and the SHA-256 of the backup from the output of db-backup.sh STORE=bucket
#                        (step outputs object and sha256) and prints the rows of each database
#   verify <key> <sha>   the object is in the bucket, is the latest backup of the environment and has that SHA-256, read
#                        back from the bucket and in its .sha256; only then the step output verified=true is written
#
# Env: ENVIRONMENT (qa|production), the AWS credentials, BACKUP_PASSPHRASE and ADMIN_CIDR (preflight), GH_TOKEN
# (last-duration), GITHUB_OUTPUT.
set -euo pipefail
# shellcheck source=.github/scripts/db-common.sh
. "$(dirname "$0")/db-common.sh"

command=${1:?usage: $0 last-duration | preflight | instance | read-backup <log> | verify <key> <sha256>}
export ENV=${ENVIRONMENT:-${ENV:-}}
case $ENV in qa | production) ;; *) echo "ENVIRONMENT must be qa or production, not '$ENV'." >&2; exit 2 ;; esac
stable=(N8N_ENCRYPTION_KEY MQTT_INGESTOR_PASSWORD MQTT_SENSOR_PASSWORD samba-ad-secrets)
fail() { echo "::error::$*" >&2; exit 1; }
output() { if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "$1" >>"$GITHUB_OUTPUT"; fi; }

case $command in
  last-duration)
    # "<minutes> <time it ended>" of the last successful run for this environment, or nothing.
    query='[.[] | select(.displayTitle == "environment-down '"$ENV"'")][0] |
      if . == null then "" else "\(((.updatedAt | fromdate) - (.startedAt | fromdate)) / 60 | floor) \(.updatedAt)" end'
    if ! last=$(gh run list --workflow environment-down.yml --repo "${GITHUB_REPOSITORY:-yawar-uce/Yawar-Backend}" \
      --status success --limit 50 --json displayTitle,startedAt,updatedAt --jq "$query" 2>/dev/null); then
      echo "The time of the last shutdown of $ENV could not be read from GitHub."
    elif [ -n "$last" ]; then
      echo "The last shutdown of $ENV took ${last%% *} min (${last#* }). The lab session must last longer than that."
    else
      echo "No earlier shutdown of $ENV: how long it takes is not known yet."
    fi
    ;;
  preflight)
    missing=()
    for name in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN ADMIN_CIDR BACKUP_PASSPHRASE; do
      [ -n "${!name:-}" ] || missing+=("$name")
    done
    [ ${#missing[@]} -eq 0 ] || fail "Missing in the GitHub environment $ENV: ${missing[*]} (docs/DEPLOYMENT.md)."
    [ "${#BACKUP_PASSPHRASE}" -ge 12 ] || fail "BACKUP_PASSPHRASE of the GitHub environment $ENV must have at least 12 characters."
    aws sts get-caller-identity >/dev/null 2>&1 ||
      fail "The AWS credentials are expired. Start the lab, run 'make aws-secrets ENV=$ENV DEPLOY=0' and run the shutdown again. Nothing was touched."
    # Only the names are asked for: no value leaves SSM.
    names=()
    for name in "${stable[@]}"; do names+=("/yawar/$ENV/secrets/$name"); done
    found=$(aws ssm get-parameters --names "${names[@]}" --query 'Parameters[].Name' --output text) ||
      fail "The stable secrets of $ENV could not be looked up in SSM. Nothing was touched."
    absent=()
    for name in "${stable[@]}"; do
      tr '\t' '\n' <<<"$found" | grep -qx "/yawar/$ENV/secrets/$name" || absent+=("$name")
    done
    [ ${#absent[@]} -eq 0 ] ||
      fail "Stable secrets of $ENV that are not in SSM (/yawar/$ENV/secrets/): ${absent[*]}. They would be lost with the cluster. Deploy the environment once more, which copies them, and run the shutdown again. Nothing was touched."
    echo "Checks passed: the credentials work, BACKUP_PASSPHRASE is set and the ${#stable[@]} stable secrets of $ENV are in SSM."
    ;;
  instance)
    db_target
    echo "$instance"
    ;;
  read-backup)
    log=${2:?usage: $0 read-backup <log>}
    object=$(sed -n 's/^Backup kept: s3:\/\/[^/ ]*\/\(backups\/[^ ]*\.tar\.gpg\) .*/\1/p' "$log" | tail -n1)
    sha=$(sed -n 's/^SHA256 \([0-9a-f]\{64\}\)$/\1/p' "$log" | tail -n1)
    [ -n "$object" ] && [ -n "$sha" ] || fail "The backup did not report an object kept in the bucket and its SHA-256: nothing is destroyed."
    output "object=$object"
    output "sha256=$sha"
    echo "Backup: $object"
    echo "SHA-256: $sha"
    grep -E '^(database |directory: |tls: |n8n: )' "$log" || true
    ;;
  verify)
    key=${2:?usage: $0 verify <key> <sha256>}
    sha=${3:?usage: $0 verify <key> <sha256>}
    [[ $sha =~ ^[0-9a-f]{64}$ ]] || fail "'$sha' is not a SHA-256: nothing is destroyed."
    db_target
    latest=$(kept_backups | tail -n1) || fail "The backups of s3://$bucket/backups/$ENV/ could not be listed: nothing is destroyed."
    [ "$latest" = "$key" ] ||
      fail "s3://$bucket/$key is not the latest backup of $ENV in the bucket (that is ${latest:-none}): nothing is destroyed."
    actual=$(object_sha256 "$key") || fail "s3://$bucket/$key could not be read back: nothing is destroyed."
    [ "$actual" = "$sha" ] || fail "s3://$bucket/$key does not have the SHA-256 the backup reported: nothing is destroyed."
    beside=$(aws s3 cp --only-show-errors "s3://$bucket/$key.sha256" - 2>/dev/null | cut -d' ' -f1 || true)
    [ "$beside" = "$sha" ] || fail "s3://$bucket/$key.sha256 does not say the SHA-256 the backup reported: nothing is destroyed."
    echo "Verified: s3://$bucket/$key is the latest backup of $ENV and has the SHA-256 $sha."
    output "verified=true"
    ;;
  *) echo "usage: $0 last-duration | preflight | instance | read-backup <log> | verify <key> <sha256>" >&2; exit 2 ;;
esac
