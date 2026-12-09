#!/usr/bin/env bash
# Markdown notes of a release (YAW-223): the PRs merged since the previous version tag, then their commits by type.
#
# Usage: release-notes.sh <commit> <version>
set -euo pipefail

commit=${1:?usage: $0 <commit> <version>}
version=${2:?version}
last=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' "$commit" 2>/dev/null || true)
range=${last:+$last..}$commit
repo=${GITHUB_REPOSITORY:-}

echo "## $version"
echo
echo "Commit \`$(git rev-parse --short "$commit")\`${last:+, changes since $last}. Deployed to production and verified in qa first."
echo
echo "### Pull requests"
git log --merges --format=%s "$range" |
  sed -n 's/^Merge pull request #\([0-9]*\) from [^/]*\/\(.*\)$/\1 \2/p' |
  grep -vE ' (dev|qa|release/production-[1-7])$' |
  while read -r number branch; do
    if [ -n "$repo" ]; then echo "- [#$number](https://github.com/$repo/pull/$number) \`$branch\`"; else echo "- #$number \`$branch\`"; fi
  done || true
echo
# The first release is the promotion to production in 8 parts (docs/BRANCHING.md): one line per part, with its PR.
if [ -z "$last" ]; then
  echo "### Promotion to production in 8 parts"
  while IFS=$'\t' read -r part deploy title; do
    head=release/production-$part
    [ "$part" != 8 ] || head=qa
    number=$(git log --merges --format=%s "$range" | sed -n "s/^Merge pull request #\([0-9]*\) from [^/]*\/${head//\//\\/}\$/\1/p" | head -1)
    link=${number:+, #$number}
    if [ -n "$number" ] && [ -n "$repo" ]; then link=", [#$number](https://github.com/$repo/pull/$number)"; fi
    echo "- Part $part ($deploy): $title$link"
  done < <("$(dirname "${BASH_SOURCE[0]}")/release-parts.sh" list)
  echo
fi
section() { # <title> <regex of the type>
  local lines
  lines=$(git log --no-merges --format=%s "$range" | grep -E "^[^ ]+ ($2)(\([a-z0-9-]+\))?!?: " || true)
  [ -n "$lines" ] || return 0
  echo "### $1"
  while IFS= read -r line; do echo "- $line"; done <<<"$lines"
  echo
}
section "Features" "feat"
section "Fixes" "fix"
section "Tests" "test"
section "CI, build and infrastructure" "ci|build"
section "Other" "docs|style|refactor|perf|chore|revert"
