#!/usr/bin/env bash
# Production deploys only what qa verified: prints the id of the latest successful qa run of deploy.yml whose commit has
# the same files (Git tree) as HEAD. Needs the history of the qa branch (checkout with fetch-depth 0).
#
# Env: GH_TOKEN
set -euo pipefail

tree=$(git rev-parse 'HEAD^{tree}')
runs=$(gh run list --workflow deploy.yml --branch qa --status success --limit 30 --json databaseId,headSha \
  --jq '.[] | "\(.databaseId) \(.headSha)"')
while read -r id sha; do
  [ -n "$id" ] || continue
  if [ "$(git rev-parse -q --verify "$sha^{tree}" || true)" = "$tree" ]; then
    echo "$id"
    exit 0
  fi
done <<<"$runs"
echo "::error::No successful qa deployment has the same files as this commit: promote it through qa first." >&2
exit 1
