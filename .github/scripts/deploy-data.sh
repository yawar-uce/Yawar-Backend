#!/usr/bin/env bash
# The data of a deployment (deploy.yml, YAW-364). An environment is destroyed between lab sessions and created again:
# its data comes back from the latest backup kept in the bucket (YAW-360), unless qa is asked to keep the seed data.
#
#   mode      checks the input: backup (default) or seed; seed is only for qa. Step output data.
#   prepare   the node gets the sources of the commit and says whether its cluster is new (deploy/aws/node-data-state.sh).
#             Step output state: new | in-use.
#   tls       before the chart is installed: a new cluster gets the certificate of the latest backup, so that the Ingress
#             finds it and cert-manager requests none. No backup yet is not an error here.
#   restore   after the chart: a new cluster gets the data of the latest backup. With data=seed nothing is restored.
#             No backup in the bucket: on the very first deployment of the environment it behaves as seed and says so;
#             if the environment had backups before, it stops: it is never started with empty data silently.
#
# A cluster that already has its data (state in-use: it was restored, or it accepted the seed data, or it was running
# before this change) is never replaced by a deployment: make db-restore ENV=<env> FILE=latest does that on purpose.
#
# Env: ENVIRONMENT (qa|production), DATA (backup|seed, empty: backup), STATE (new|in-use, from prepare), INSTANCE,
#      GIT_SHA, PUBLIC_URL, DB_MODE, BACKUP_PASSPHRASE (read by the restore, never an argument), GH_TOKEN, GITHUB_OUTPUT.
#      DB_RESTORE and SSM_RUN replace the two scripts in the tests.
set -euo pipefail
here=$(cd "$(dirname "$0")" && pwd)
command=${1:?usage: $0 mode | prepare | tls | restore}
env=${ENVIRONMENT:-}
case $env in qa | production) ;; *) echo "ENVIRONMENT must be qa or production, not '$env'." >&2; exit 2 ;; esac
data=${DATA:-backup}
db_restore=${DB_RESTORE:-$here/db-restore.sh}
ssm_run=${SSM_RUN:-$here/../../deploy/aws/ssm-run.sh}
node_state=$here/../../deploy/aws/node-data-state.sh
fail() { echo "::error::$*"; exit 1; }
output() { if [ -n "${GITHUB_OUTPUT:-}" ]; then echo "$1" >>"$GITHUB_OUTPUT"; fi; }
check_data() {
  case $data in
    backup) ;;
    seed) [ "$env" = qa ] || fail "data=seed is only for qa: $env always starts on its latest backup. Nothing was done." ;;
    *) fail "data must be backup or seed, not '$data'. Nothing was done." ;;
  esac
}
check_state() { case ${STATE:-} in new | in-use) ;; *) fail "STATE must be new or in-use, not '${STATE:-}' (the step that prepares the node says it)." ;; esac; }
# The restore of db-restore.sh for this environment: <ONLY>; its output goes to the log and to $log.
restore() {
  local status=0
  ENV=$env FILE=latest ONLY=$1 CONFIRM=$env SKIP_BLOOD_KEY_CHECK=1 DB_MODE=${DB_MODE:-in-cluster} \
    PUBLIC_URL=${PUBLIC_URL:-} "$db_restore" >"$log" 2>&1 || status=$?
  cat "$log"
  return "$status"
}
mark() { "$ssm_run" "${INSTANCE:?}" "$node_state" "ENVIRONMENT=$env" "GIT_SHA=${GIT_SHA:?}" "ACTION=mark" "ORIGIN=$1" >/dev/null; } # <origin>
# Whether this environment ever had a backup kept in the bucket: the record that db-backup.sh writes in SSM, or a
# shutdown that finished (it only destroys after a verified backup). Two places, because a new AWS account has neither
# the bucket nor the record. Prints the reason, or nothing; fails if one of them cannot be asked.
had_backups() {
  local record shutdowns
  record=$(aws ssm get-parameters --names "/yawar/$env/backups/latest" --query 'Parameters[].Value' --output text) || return 1
  case $record in "" | None) ;; *) echo "SSM records $record as its last backup"; return 0 ;; esac
  shutdowns=$(gh run list --workflow environment-down.yml --repo "${GITHUB_REPOSITORY:-yawar-uce/Yawar-Backend}" \
    --status success --limit 100 --json displayTitle \
    --jq '[.[] | select(.displayTitle == "environment-down '"$env"'")] | length') || return 1
  [[ $shutdowns =~ ^[0-9]+$ ]] || return 1
  if [ "$shutdowns" -gt 0 ]; then echo "$shutdowns shutdown(s) of $env finished, each after a verified backup"; fi
}

log=$(mktemp)
trap 'rm -f "$log"' EXIT
case $command in
  mode)
    check_data
    output "data=$data"
    if [ "$data" = seed ]; then
      echo "data=seed: a new cluster of $env keeps the seed data; no backup is restored."
    else
      echo "data=backup: a new cluster of $env gets its latest backup; a cluster that already has its data keeps it."
    fi
    ;;
  prepare)
    "$ssm_run" "${INSTANCE:?}" "$node_state" "ENVIRONMENT=$env" "GIT_SHA=${GIT_SHA:?}" "ACTION=prepare" | tee "$log"
    state=$(sed -n 's/^data-state: \(new\|in-use\)\( .*\)\{0,1\}$/\1/p' "$log" | tail -n1)
    [ -n "$state" ] || fail "The node did not say whether the cluster of $env has its data: nothing is installed."
    output "state=$state"
    ;;
  tls)
    check_data
    check_state
    if [ "$STATE" != new ]; then echo "The cluster of $env has its data and its certificate: nothing is restored."; exit 0; fi
    if [ "$data" = seed ]; then echo "data=seed: no certificate is restored; cert-manager will request a new one."; exit 0; fi
    status=0
    restore tls || status=$?
    case $status in
      0) ;;
      3) echo "No backup of $env in the bucket: there is no certificate to restore; cert-manager will request a new one." ;;
      *) fail "The latest backup of $env could not be read for its certificate (above). The chart was not installed: fix the cause (BACKUP_PASSPHRASE of the GitHub environment $env is the usual one) and run the deployment again." ;;
    esac
    ;;
  restore)
    check_data
    check_state
    if [ "$STATE" != new ]; then
      echo "The data of the cluster of $env is in use: a deployment does not replace it. 'make db-restore ENV=$env FILE=latest' replaces it with the latest backup on purpose."
      exit 0
    fi
    if [ "$data" = seed ]; then
      mark seed
      echo "data=seed: the restore is skipped; $env runs on the seed data." | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
      exit 0
    fi
    status=0
    restore "" || status=$?
    case $status in
      0)
        echo "The data of $env is the one of $(sed -n 's/^Backup: //p' "$log" | tail -n1)." | tee -a "${GITHUB_STEP_SUMMARY:-/dev/null}"
        ;;
      3)
        reason=$(had_backups) ||
          fail "There is no backup of $env in the bucket, and whether it ever had one could not be found out (SSM or GitHub did not answer): $env is not started with empty data. Run the deployment again."
        if [ -n "$reason" ]; then
          fail "There is no backup of $env in the bucket, but $env had backups before ($reason): it is not started with empty data. Put the copy of the PC back with 'make db-restore ENV=$env FILE=backups/<file>' and run the deployment again."
        fi
        mark seed
        echo "::notice::First deployment of $env: there is no backup yet, so it behaves as data=seed and keeps the seed data."
        echo "First deployment of $env: no backup yet; it behaves as data=seed." >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
        ;;
      *)
        stopped=$(grep -o 'the restore did not finish: .* stay stopped[^;]*' "$log" | tail -n1 || true)
        fail "The data of $env was not restored (above): ${stopped:-no service was left stopped}. Fix the cause and run the deployment again: the restore starts over, which is safe."
        ;;
    esac
    ;;
  *) echo "usage: $0 mode | prepare | tls | restore" >&2; exit 2 ;;
esac
