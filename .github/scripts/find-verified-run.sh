#!/usr/bin/env bash
# Production deploys only what qa verified: prints the id of the latest successful qa run of deploy.yml whose commit has
# the same files (Git tree) as HEAD. Needs the history of the qa branch (checkout with fetch-depth 0).
#
# With `-- <pathspec>...` (the promotion in 8 parts, docs/BRANCHING.md) only those files must be the same: the latest
# successful qa run whose commit has them unchanged.
#
# Usage: find-verified-run.sh [-- <pathspec>...]      Env: GH_TOKEN
set -euo pipefail

paths=()
if [ "${1:-}" = -- ]; then
  shift
  paths=("$@")
fi
tree=$(git rev-parse 'HEAD^{tree}')
same_files() { # <sha>
  if [ ${#paths[@]} -eq 0 ]; then
    [ "$(git rev-parse -q --verify "$1^{tree}" || true)" = "$tree" ]
  else
    git cat-file -e "$1^{commit}" 2>/dev/null && git diff --quiet HEAD "$1" -- "${paths[@]}"
  fi
}
runs=$(gh run list --workflow deploy.yml --branch qa --status success --limit 30 --json databaseId,headSha \
  --jq '.[] | "\(.databaseId) \(.headSha)"')
while read -r id sha; do
  [ -n "$id" ] || continue
  if same_files "$sha"; then
    echo "$id"
    exit 0
  fi
done <<<"$runs"
echo "::error::No successful qa deployment has the same files as this commit: promote it through qa first." >&2
exit 1
