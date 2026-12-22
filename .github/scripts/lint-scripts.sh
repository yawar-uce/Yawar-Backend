#!/usr/bin/env bash
# Lints every tracked shell script with shellcheck (warnings and errors) and every workflow with actionlint, which also
# runs shellcheck on the "run:" blocks. Both tools are pinned and their downloads checksum-verified, so a pull request
# and a PC see the same findings; they are kept in LINT_TOOLS_DIR (default: RUNNER_TEMP, or ~/.cache/yawar-lint).
#
# Usage: lint-scripts.sh            (from anywhere; Linux x86_64)
set -euo pipefail

shellcheck_version=0.10.0
shellcheck_sha256=6c881ab0698e4e6ea235245f22832860544f17ba386442fe7e9d629f8cbedf87
actionlint_version=1.7.7
actionlint_sha256=023070a287cd8cccd71515fedc843f1985bf96c436b7effaecce67290e7e0757

root=$(cd "$(dirname "$0")/../.." && pwd)
tools=${LINT_TOOLS_DIR:-${RUNNER_TEMP:-$HOME/.cache}/yawar-lint}
shellcheck=$tools/shellcheck-$shellcheck_version/shellcheck
actionlint=$tools/actionlint-$actionlint_version/actionlint

fetch() { # <url> <sha256> <directory> <tar options...>: downloads, verifies and unpacks
  local url=$1 sha256=$2 dir=$3 archive
  shift 3
  mkdir -p "$dir"
  archive=$dir/download
  curl -sSfLo "$archive" "$url"
  echo "$sha256  $archive" | sha256sum -c - >/dev/null
  tar -C "$dir" -xf "$archive" "$@"
  rm "$archive"
}
[ -x "$shellcheck" ] || fetch "https://github.com/koalaman/shellcheck/releases/download/v$shellcheck_version/shellcheck-v$shellcheck_version.linux.x86_64.tar.xz" \
  "$shellcheck_sha256" "$(dirname "$shellcheck")" --strip-components=1 "shellcheck-v$shellcheck_version/shellcheck"
[ -x "$actionlint" ] || fetch "https://github.com/rhysd/actionlint/releases/download/v$actionlint_version/actionlint_${actionlint_version}_linux_amd64.tar.gz" \
  "$actionlint_sha256" "$(dirname "$actionlint")" actionlint

cd "$root"
status=0

# Scripts that had findings when the linter was added (YAW-355): for them, and only for them, these four codes are not
# reported (unused or externally assigned variables, an empty assignment, unused arguments). Every other script, and
# every new one, is checked in full. Remove a script from this list when it is cleaned.
baseline=(
  .github/scripts/db-common.sh
  .github/scripts/release-parts.sh
  .github/scripts/test-release-parts.sh
  deploy/ad/seed-users.sh
  deploy/helm/yawar/files/ad/seed-users.sh
  deploy/helm/yawar/files/rds/bootstrap-databases.sh
)
known() { local file; for file in "${baseline[@]}"; do [ "$file" = "$1" ] && return 0; done; return 1; }
strict=()
while IFS= read -r file; do
  known "$file" || strict+=("$file")
done < <(git ls-files '*.sh')
"$shellcheck" --external-sources --severity=warning "${strict[@]}" || status=1
"$shellcheck" --external-sources --severity=warning --exclude=SC2034,SC2120,SC1007,SC2154 "${baseline[@]}" || status=1
echo "shellcheck $shellcheck_version: ${#strict[@]} scripts checked in full, ${#baseline[@]} with the baseline"

# SC2086 at info level: workflows expand lists of options on purpose (e.g. $COMPOSE --profile ...).
"$actionlint" -shellcheck "$shellcheck" -ignore 'SC2086:info' || status=1
echo "actionlint $actionlint_version: $(find .github/workflows -name '*.yml' | wc -l | tr -d ' ') workflows checked"

[ "$status" -eq 0 ] || { echo "the linters found problems (above)" >&2; exit 1; }
echo "all scripts and workflows pass the linters"
