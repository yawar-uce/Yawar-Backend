#!/usr/bin/env bash
# Waits until the ci workflow of a pushed commit has finished and fails unless it succeeded: nothing is deployed
# without its tests.
#
# Usage: wait-for-ci.sh <sha>     Env: GH_TOKEN, TIMEOUT_S (2400), POLL_S (30)
set -euo pipefail

sha=${1:?usage: $0 <sha>}
deadline=$((SECONDS + ${TIMEOUT_S:-2400}))
while :; do
  state=$(gh run list --workflow ci.yml --commit "$sha" --event push --limit 1 --json status,conclusion \
    --jq '.[0] | if . == null then "missing" else "\(.status) \(.conclusion)" end')
  case $state in
    "completed success") echo "ci succeeded for $sha"; exit 0 ;;
    completed*) echo "::error::ci finished as '${state#completed }' for $sha: fix it or re-run it, then re-run this deployment."; exit 1 ;;
  esac
  [ "$SECONDS" -lt "$deadline" ] || { echo "::error::ci did not finish in time for $sha (state: $state)."; exit 1; }
  echo "waiting for ci ($state)"
  sleep "${POLL_S:-30}"
done
