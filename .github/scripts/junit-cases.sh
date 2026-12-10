#!/usr/bin/env bash
# Runs named checks and writes a JUnit report with one test case per check, so that a job that is not a Maven or k6 job (shell
# tests, Terraform, Helm, Keycloak, n8n, AD...) publishes a "<job> results" check with its totals as the others do (YAW-29).
# Every check runs even when one fails; the exit code is 1 when any failed.
#
# Usage: junit-cases.sh <suite> <report.xml> "<name>::<command>"...   (each command runs with bash -c, from the current folder)
set -uo pipefail

suite=${1:?usage: $0 <suite> <report.xml> "<name>::<command>"...}
out=${2:?usage: $0 <suite> <report.xml> "<name>::<command>"...}
shift 2
[ $# -gt 0 ] || { echo "junit-cases: no check given for $suite" >&2; exit 1; }

esc() { sed -e 's/&/\&amp;/g' -e 's/</\&lt;/g' -e 's/>/\&gt;/g' -e 's/"/\&quot;/g' | tr -d '\000-\010\013\014\016-\037'; }

mkdir -p "$(dirname "$out")"
tests=0
failures=0
cases=""
total_start=$SECONDS
for spec in "$@"; do
  name=${spec%%::*}
  cmd=${spec#*::}
  log=$(mktemp)
  start=$SECONDS
  echo "::group::$suite: $name"
  if bash -c "$cmd" >"$log" 2>&1; then status=passed; else status=failed; fi
  cat "$log"
  echo "::endgroup::"
  echo "$suite: $name: $status"
  secs=$((SECONDS - start))
  tests=$((tests + 1))
  open="    <testcase classname=\"$(esc <<<"$suite")\" name=\"$(esc <<<"$name")\" time=\"$secs\">"
  if [ "$status" = passed ]; then
    cases+="$open"$'\n'"      <system-out>$(tail -n 20 "$log" | esc)</system-out>"$'\n'"    </testcase>"$'\n'
  else
    failures=$((failures + 1))
    cases+="$open"$'\n'"      <failure message=\"the check failed\">$(tail -n 40 "$log" | esc)</failure>"$'\n'"    </testcase>"$'\n'
  fi
  rm -f "$log"
done

{
  echo '<?xml version="1.0" encoding="UTF-8"?>'
  echo "<testsuite name=\"$(esc <<<"$suite")\" tests=\"$tests\" failures=\"$failures\" errors=\"0\" skipped=\"0\" time=\"$((SECONDS - total_start))\">"
  printf '%s' "$cases"
  echo '</testsuite>'
} >"$out"

echo "junit-cases: $suite: $tests checks, $failures failed -> $out"
[ "$failures" -eq 0 ]
