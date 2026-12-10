#!/usr/bin/env bash
# Tests of the guard of the test jobs of a part (YAW-29): a job of a part is never green without having run tests.
#   - require-tests.sh fails with no report, with an empty report and with only skipped tests, and passes with tests;
#   - ci.yml: in a part every job that tests fails when it has nothing to run, the four test jobs check their reports,
#     and `load` runs the gate profile in a part.
set -euo pipefail

scripts=$(cd "$(dirname "$0")" && pwd)
ci_yml=$scripts/../workflows/ci.yml
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

ok() { # <name> <command...>: must succeed
  local name=$1
  shift
  if "$@" >"$tmp/out" 2>&1; then echo "PASS $name"; else echo "FAIL $name"; sed 's/^/    /' "$tmp/out"; failures=$((failures + 1)); fi
}
no() { # <name> <command...>: must fail
  local name=$1
  shift
  if "$@" >"$tmp/out" 2>&1; then echo "FAIL $name (it passed)"; failures=$((failures + 1)); else echo "PASS $name"; fi
}
eq() { # <name> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "PASS $1"; else echo "FAIL $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}

report() { # <file> <tests> <failures> <errors> <skipped>
  mkdir -p "$(dirname "$1")"
  printf '<?xml version="1.0"?>\n<testsuite name="x" tests="%s" errors="%s" skipped="%s" failures="%s" time="1"></testsuite>\n' "$2" "$4" "$5" "$3" >"$1"
}

cd "$tmp"
req=$scripts/require-tests.sh
no "no report at all: the job fails" "$req" unit 'm/target/surefire-reports/TEST-*.xml'
report m/target/surefire-reports/TEST-empty.xml 0 0 0 0
no "a report without tests: the job fails" "$req" unit 'm/target/surefire-reports/TEST-*.xml'
rm m/target/surefire-reports/TEST-empty.xml
report m/target/surefire-reports/TEST-skipped.xml 3 0 0 3
no "only skipped tests: the job fails" "$req" unit 'm/target/surefire-reports/TEST-*.xml'
report m/target/surefire-reports/TEST-a.xml 4 0 0 0
report n/target/surefire-reports/TEST-b.xml 6 1 0 1
ok "tests ran: the job passes" "$req" unit '*/target/surefire-reports/TEST-a.xml' '*/target/surefire-reports/TEST-b.xml'
eq "the totals add up the reports of every module" "unit: 10 tests, 1 failures, 0 errors, 1 skipped, in 2 report files" \
  "$("$req" unit '*/target/surefire-reports/TEST-a.xml' '*/target/surefire-reports/TEST-b.xml')"
report load-tests/results/junit.xml 2 0 0 0
ok "the k6 report counts too" "$req" 'load (k6)' load-tests/results/junit.xml

# --- ci.yml: in a part no test job is green without tests ---
job_text() { awk -v j="$1" '$0 == "  " j ":" {on = 1; next} on && /^  [a-z0-9-]+:$/ {exit} on' "$ci_yml"; }
count() { grep -cF -- "$1" || true; }
for job in security contracts terraform unit functional helm keycloak e2e load; do
  eq "ci.yml: $job fails in a part when it has nothing to run" 1 \
    "$(job_text "$job" | awk '/- name: Nothing to run/ {on = 1} on && /^$/ {exit} on' | count 'exit 1')"
  eq "ci.yml: $job knows whether it is in a part" 1 "$(job_text "$job" | count 'needs.scope.outputs.test_part }}')"
done
eq "ci.yml: unit checks its reports in a part" 1 "$(job_text unit | count "require-tests.sh unit '*/target/surefire-reports/TEST-*.xml'")"
eq "ci.yml: functional checks its reports in a part" 1 "$(job_text functional | count "require-tests.sh functional '*/target/failsafe-reports/TEST-*.xml'")"
eq "ci.yml: e2e checks its reports in a part" 1 "$(job_text e2e | count "require-tests.sh e2e 'e2e-tests/target/failsafe-reports/TEST-*.xml'")"
eq "ci.yml: load checks its report in a part" 1 "$(job_text load | count "require-tests.sh 'load (k6)' load-tests/results/junit.xml")"
eq "ci.yml: load runs the gate profile in a part" 1 "$(job_text load | count "make load PROFILE=\${{ env.TEST_PART != '' && 'gate' || 'smoke' }}")"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "A test job of a part is never green without tests."
