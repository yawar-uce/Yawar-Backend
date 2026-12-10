#!/usr/bin/env bash
# A test job of a part of the promotion to production (YAW-29) is never green without having run tests: fails unless the JUnit
# reports have at least one test that ran (not skipped), and prints their totals.
#
# Usage: require-tests.sh <label> <report glob>...   e.g. require-tests.sh unit '*/target/surefire-reports/TEST-*.xml'
# Exit:  0 tests ran, 1 no report or no test ran (also when a test failed: the job fails on its own for that)
set -euo pipefail
shopt -s nullglob

label=${1:?usage: $0 <label> <report glob>...}
shift

attr() { grep -m1 -o "<testsuite [^>]*>" "$1" | grep -o " $2=\"[0-9]*\"" | head -1 | tr -dc '0-9'; }

files=0 tests=0 failures=0 errors=0 skipped=0
for pattern in "$@"; do
  for xml in $pattern; do # the glob is expanded here, relative to the current directory
    [ -f "$xml" ] || continue
    files=$((files + 1))
    tests=$((tests + $(attr "$xml" tests || echo 0)))
    failures=$((failures + $(attr "$xml" failures || echo 0)))
    errors=$((errors + $(attr "$xml" errors || echo 0)))
    skipped=$((skipped + $(attr "$xml" skipped || echo 0)))
  done
done

ran=$((tests - skipped))
summary="$label: $tests tests, $failures failures, $errors errors, $skipped skipped, in $files report files"
echo "$summary"
if [ -n "${GITHUB_STEP_SUMMARY:-}" ]; then echo "**$summary**" >>"$GITHUB_STEP_SUMMARY"; fi
if [ "$files" -eq 0 ]; then
  echo "::error::$label: no test report found ($*): a job of a part must run tests, it cannot be green without them." >&2
  exit 1
fi
if [ "$ran" -le 0 ]; then
  echo "::error::$label: no test ran: a job of a part must run tests, it cannot be green without them." >&2
  exit 1
fi
