#!/usr/bin/env bash
# Next stable version of the repository (YAW-223): one global SemVer tag vX.Y.Z, only for production commits.
# The bump comes from the commits since the last version tag (gitmoji + Conventional Commits):
#   "<emoji> <type>(<scope>)!: ..." or "BREAKING CHANGE" in a body  -> major
#   "<emoji> feat..."                                                  -> minor
#   anything else                                                      -> patch
# The first release is v1.0.0. Prints nothing when <commit> already has a version tag or nothing changed.
#
# Usage: next-version.sh [commit]      (needs the full history and the tags: fetch-depth 0)
set -euo pipefail

commit=${1:-HEAD}
if git tag --points-at "$commit" | grep -qE '^v[0-9]+\.[0-9]+\.[0-9]+$'; then
  exit 0
fi
last=$(git describe --tags --abbrev=0 --match 'v[0-9]*.[0-9]*.[0-9]*' "$commit" 2>/dev/null || true)
if [ -z "$last" ]; then
  echo v1.0.0
  exit 0
fi

log=$(git log --no-merges --format='%s%n%b' "$last..$commit")
[ -n "$log" ] || exit 0
IFS=. read -r major minor patch <<<"${last#v}"
if grep -qE '^[^ ]+ [a-z]+(\([a-z0-9-]+\))?!: |^BREAKING CHANGE' <<<"$log"; then
  echo "v$((major + 1)).0.0"
elif grep -qE '^[^ ]+ feat(\([a-z0-9-]+\))?: ' <<<"$log"; then
  echo "v$major.$((minor + 1)).0"
else
  echo "v$major.$minor.$((patch + 1))"
fi
