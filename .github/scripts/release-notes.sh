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
  grep -vE ' (dev|qa|release/production-[0-9]+)$' |
  while read -r number branch; do
    if [ -n "$repo" ]; then echo "- [#$number](https://github.com/$repo/pull/$number) \`$branch\`"; else echo "- #$number \`$branch\`"; fi
  done || true
echo
# The first release is the promotion to production in parts (docs/BRANCHING.md): one line per part, with its PR when it was
# merged with a merge commit. The parts are the commits "🚀 release(production): part <n> of <N> — <contents>" (and the merged
# release/production-<n> branches); the last part is the merge from qa.
if [ -z "$last" ]; then
  titles=$(git log --no-merges --format=%s "$range" |
    sed -n 's/^🚀 release(production): part \([0-9][0-9]*\) of \([0-9][0-9]*\) — \(.*\)$/\1\t\2\t\3/p' | sort -t$'\t' -k1,1n -u)
  merged=$(git log --merges --format=%s "$range" |
    sed -n 's/^Merge pull request #\([0-9]*\) from [^/]*\/release\/production-\([0-9][0-9]*\)$/\2 \1/p')
  qa_number=$(git log --merges --format=%s "$range" | sed -n 's/^Merge pull request #\([0-9]*\) from [^/]*\/qa$/\1/p' | head -1)
  numbers=$({ cut -f1 <<<"$titles"; cut -d' ' -f1 <<<"$merged"; } | grep -E '^[0-9]+$' | sort -n -u || true)
  total=$(cut -f2 <<<"$titles" | sort -n | tail -1)
  total=${total:-$(($(grep -c . <<<"$numbers" || true) + 1))}
  echo "### Promotion to production in $total parts"
  link() { # <pr number>
    if [ -z "$1" ]; then return 0; fi
    if [ -n "$repo" ]; then echo ", [#$1](https://github.com/$repo/pull/$1)"; else echo ", #$1"; fi
  }
  while read -r part; do
    [ -n "$part" ] || continue
    title=$(awk -F'\t' -v n="$part" '$1 == n {print $3}' <<<"$titles")
    number=$(awk -v n="$part" '$1 == n {print $2}' <<<"$merged")
    echo "- Part $part of $total${title:+: $title}$(link "$number")"
  done <<<"$numbers"
  echo "- Part $total of $total: qa → production, with the tag and the Release$(link "$qa_number")"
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
