#!/usr/bin/env bash
# Shuts an environment down from the PC (YAW-365): starts the workflow environment-down.yml (YAW-363), follows its run,
# prints the data the environment had and the name of the backup the run made, and downloads that backup with its
# .sha256 to backups/ after verifying the SHA-256, before it reports success. The workflow does everything in AWS (the
# verified backup, then the destruction of the root of the environment); this command destroys nothing by itself.
#
# Usage: make env-down ENV=qa|production [AWS_PROFILE=<name>] [DOWNLOAD=0] [CONFIRM=<env>]
#   DOWNLOAD=0   the backup is not downloaded; it stays in the bucket, where the next deployment takes it from.
#   CONFIRM      otherwise asked: the name of the environment.
#   AWS_PROFILE  as in make aws-secrets: without it, the profile named like ENV if there is one, otherwise default.
# Env: BACKUP_DIR (default backups/, ignored by git), POLL_S.
# Needs `gh` signed in and the lab credentials of that account in ~/.aws/credentials, for the account check and the
# download. The workflow uses the credentials of the GitHub environment: make aws-secrets ENV=<env> DEPLOY=0 renews them.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
# shellcheck source=.github/scripts/aws-account.sh
. "$here/aws-account.sh"

env=${ENV:-}
case $env in
  qa | production) ;;
  *) echo "ENV must be qa or production (make env-down ENV=qa): a shutdown has no default environment." >&2; exit 2 ;;
esac
download=${DOWNLOAD:-1}
case $download in 0 | 1) ;; *) echo "DOWNLOAD must be 0 or 1, not '$download'. Nothing was started." >&2; exit 2 ;; esac
dir=${BACKUP_DIR:-$here/../../backups}
poll=${POLL_S:-5}
workflow=environment-down.yml
fail() { echo "$*" >&2; exit 1; }

aws_profile_for "$env"
aws_account_check "$env" "Nothing was started."

confirm=${CONFIRM:-}
if [ -z "$confirm" ]; then
  [ -t 0 ] || { echo "Set CONFIRM=$env to shut $env down. Nothing was started." >&2; exit 2; }
  read -rp "This backs up and DESTROYS the environment $env: its nodes and its cluster. Its addresses, images, backups and stable secrets stay. Type $env to continue: " confirm
fi
[ "$confirm" = "$env" ] || fail "Not confirmed: nothing was started."

# The newest run of the workflow for this environment (0: none). Run ids only grow, so the run that this command starts
# is the one with a greater id: the clocks of the PC and of GitHub are not compared.
last_run() {
  local id
  id=$(gh run list --workflow "$workflow" --repo "$backend_repo" --event workflow_dispatch --limit 20 \
    --json databaseId,displayTitle \
    --jq '[.[] | select(.displayTitle == "environment-down '"$env"'") | .databaseId] | max // 0') || return 1
  [[ $id =~ ^[0-9]+$ ]] || return 1
  echo "$id"
}
before=$(last_run) || fail "The runs of $workflow could not be listed (gh). Nothing was started."
gh workflow run "$workflow" --ref "$env" --repo "$backend_repo" -f "environment=$env"
run=
for _ in $(seq 1 24); do
  sleep "$poll"
  latest=$(last_run) || continue
  if [ "$latest" -gt "$before" ]; then
    run=$latest
    break
  fi
done
[ -n "$run" ] ||
  fail "The shutdown of $env was asked for, but its run did not appear: look at https://github.com/$backend_repo/actions/workflows/$workflow before running this again."
url=https://github.com/$backend_repo/actions/runs/$run
echo "Shutdown of $env started: $url"
if [ "$env" = production ]; then echo "It waits for the approval of the production environment."; fi
gh run watch "$run" --repo "$backend_repo" --exit-status --interval 30 ||
  fail "The shutdown of $env did not finish: $url. A run that fails before its backup is verified starts the services again and destroys nothing."

log=$(mktemp)
trap 'rm -f "$log"' EXIT
gh run view "$run" --repo "$backend_repo" --log >"$log" ||
  fail "The run $url succeeded, but its log could not be read: the backup is in the bucket and was not downloaded."
# What the node said when the ways in were closed (node-quiesce.sh), and what the run verified in the bucket
# (environment-down.sh verify): bucket, key and SHA-256.
state=$(sed -n 's/^.*[[:space:]]data-state: \(.*\)$/\1/p' "$log" | tail -n1)
verified=$(sed -n 's/^.*Verified: s3:\/\/\([^/ ]*\)\/\(backups\/[^ ]*\.tar\.gpg\) is the latest backup of [a-z]* and has the SHA-256 \([0-9a-f]\{64\}\)\.[[:space:]]*$/\1 \2 \3/p' "$log" | tail -n1)
[ -n "$verified" ] ||
  fail "The run $url succeeded, but its log names no verified backup: look at the run before taking $env as backed up."
read -r bucket key sha <<<"$verified"
name=${key##*/}
[ "$bucket" = "yawar-$env-downloads-$account" ] ||
  fail "The run $url kept its backup in s3://$bucket, which is not the bucket of $env in the account of the profile '$AWS_PROFILE': nothing was downloaded."
echo "Data the environment had: ${state:-not recorded}"
echo "Backup: $name"
echo "  s3://$bucket/$key, SHA-256 $sha"

if [ "$download" = 0 ]; then
  echo "DOWNLOAD=0: not downloaded. It stays in s3://$bucket/$key."
else
  still="The run finished, so the environment was destroyed, and the backup is still in the bucket: aws s3 cp s3://$bucket/$key backups/ (and its .sha256) downloads it."
  mkdir -p "$dir"
  remove() { rm -f "$dir/$name" "$dir/$name.sha256"; }
  (umask 077 &&
    aws s3 cp --only-show-errors "s3://$bucket/$key" "$dir/$name" &&
    aws s3 cp --only-show-errors "s3://$bucket/$key.sha256" "$dir/$name.sha256") || {
    remove
    fail "The backup could not be downloaded. $still"
  }
  actual=$(sha256sum "$dir/$name" | cut -d' ' -f1)
  beside=$(cut -d' ' -f1 "$dir/$name.sha256")
  if [ "$actual" != "$sha" ] || [ "$beside" != "$sha" ]; then
    remove
    fail "The downloaded backup does not have the SHA-256 the run verified: removed. $still"
  fi
  echo "Backup saved: $dir/$name (and $name.sha256), SHA-256 verified. Without the passphrase it cannot be read."
fi
echo "The environment $env is shut down. 'make aws-secrets ENV=$env' brings it back in the next lab session."
