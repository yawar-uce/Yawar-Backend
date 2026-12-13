#!/usr/bin/env bash
# Tests of the guard of the test jobs of a part (YAW-29): a job of a part is never green without having run tests.
#   - require-tests.sh fails with no report, with an empty report and with only skipped tests, and passes with tests;
#   - junit-cases.sh turns the checks that are not Maven or k6 (shell, Terraform, Helm, Keycloak...) into test cases;
#   - release-ci.yml: a part without tests fails, every job checks its reports, and `load` runs the gate profile.
set -euo pipefail

scripts=$(cd "$(dirname "$0")" && pwd)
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
mkdir -p reports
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

# --- junit-cases.sh: the checks that are not Maven or k6 become test cases ---
cases=$scripts/junit-cases.sh
ok "all the checks pass" "$cases" shell reports/ok.xml "first::true" "second::echo fine"
eq "the report counts its checks" "2 0" "$(grep -o '<testsuite [^>]*>' reports/ok.xml | grep -oE '(tests|failures)="[0-9]+"' | tr -dc '0-9 \n' | paste -sd' ' -)"
ok "the totals of the report are those of require-tests.sh" "$req" shell reports/ok.xml
no "a failing check fails the run" "$cases" shell reports/bad.xml "good::true" "bad::echo boom; false"
eq "every check runs even when one fails, and the failure is in the report" "2 1" \
  "$(grep -o '<testsuite [^>]*>' reports/bad.xml | grep -oE '(tests|failures)="[0-9]+"' | tr -dc '0-9 \n' | paste -sd' ' -)"
eq "the output of the failed check is in its test case" 1 "$(grep -c 'boom' reports/bad.xml || true)"
no "no check at all: fails" "$cases" shell reports/none.xml

# --- release-ci.yml: in a part no test job is green without tests ---
rel=$scripts/../workflows/release-ci.yml
count() { grep -cF -- "$1" || true; }
eq "release-ci.yml: a part without tests fails" "1 1" \
  "$(count "if: \${{ matrix.kind == 'none' }}" <"$rel") $(count 'a part is never green without tests' <"$rel")"
eq "release-ci.yml: every job checks that its reports have tests that ran" 1 \
  "$(count "require-tests.sh \"\${{ matrix.name }}\" 'reports/*.xml'" <"$rel")"
eq "release-ci.yml: the check of the tests runs even when a test failed (not when cancelled)" 1 \
  "$(grep -B1 'require-tests.sh' "$rel" | count "!cancelled()")"
eq "release-ci.yml: the Maven reports are copied for unit, functional and e2e" "1 1 1" \
  "$(count 'reports/unit-' <"$rel") $(count 'reports/functional-' <"$rel") $(count 'reports/e2e-' <"$rel")"
eq "release-ci.yml: the load report is the k6 one, with a case per threshold" 1 "$(count 'cp load-tests/results/junit.xml reports/load-junit.xml' <"$rel")"
eq "release-ci.yml: load runs the gate profile" 1 "$(count 'make load PROFILE=gate' <"$rel")"

# --- the stress tests are apart from the deployment ---
dep=$scripts/../workflows/deploy.yml
str=$scripts/../workflows/stress.yml
eq "deploy.yml: only the 50-user load gate runs in the deployment" "1 0 0" \
  "$(count 'make load PROFILE=gate' <"$dep") $(count 'PROFILE=stress' <"$dep") $(count 'PROFILE=load' <"$dep")"
eq "stress.yml: it only runs by hand, from qa" "1 0 1" \
  "$(count 'workflow_dispatch:' <"$str") $(grep -cE '^  (push|pull_request|schedule|workflow_run):' "$str" || true) $(count "if: \${{ github.ref_name == 'qa' }}" <"$str")"
eq "stress.yml: it refuses to start while a deployment to qa runs, and pauses and resumes the notifications" "1 1 1" \
  "$(count 'No deployment is running' <"$str") $(count 'ACTION=pause' <"$str") $(count 'ACTION=resume' <"$str")"
eq "stress.yml: it runs the profile that was chosen and applies no infrastructure" "1 0" \
  "$(count 'make load PROFILE="$PROFILE"' <"$str") $(count 'tf apply' <"$str")"
eq "no workflow or ruleset requires the stress workflow" 0 \
  "$(grep -rlE 'stress\.yml' "$scripts/../workflows/ci.yml" "$scripts/../workflows/release-ci.yml" "$scripts/../workflows/branch-guard.yml" "$scripts/../rulesets" 2>/dev/null | wc -l)"

# --- retry.sh: what comes from outside the runner is tried again ---
retry=$scripts/retry.sh
echo 0 >"$tmp/count"
flaky() { n=$(($(cat "$tmp/count") + 1)); echo "$n" >"$tmp/count"; [ "$n" -ge 3 ]; }
export -f flaky
export tmp
ok "retry.sh: a command that fails twice and then works passes" "$retry" 5 0 bash -c flaky
eq "retry.sh: it stopped at the first success" 3 "$(cat "$tmp/count")"
echo 0 >"$tmp/count"
no "retry.sh: a command that never works fails after the attempts" "$retry" 2 0 bash -c 'n=$(($(cat "$tmp/count") + 1)); echo $n >"$tmp/count"; false'
eq "retry.sh: it tried exactly the attempts it was given" 2 "$(cat "$tmp/count")"
eq "retry.sh: it exits with the code of the last attempt" 7 "$("$retry" 2 0 bash -c 'exit 7' >/dev/null 2>&1; echo $?)"
no "retry.sh: without a command it fails" "$retry" 3 0
ci=$scripts/../workflows/ci.yml
eq "ci.yml and release-ci.yml pull the images of the stack with retries" "2 1" \
  "$(count '.github/scripts/retry.sh 5 15 docker compose' <"$ci") $(count '.github/scripts/retry.sh 5 15 $COMPOSE' <"$rel")"
eq "ci.yml and release-ci.yml pull the config job of Keycloak and build the images with retries (the cold chain job of a part too)" "2 1 2 2" \
  "$(count 'keycloak keycloak-config' <"$ci") $(count 'keycloak keycloak-config' <"$rel") $(count 'retry.sh 3 30 .github/scripts/build-stack-images.sh' <"$ci") $(count 'retry.sh 3 30 .github/scripts/build-stack-images.sh' <"$rel")"
eq "test-db-backup.sh pulls its PostgreSQL image with retries" 1 \
  "$(count 'retry.sh" 5 15 docker pull --quiet postgres:16-alpine' <"$scripts/test-db-backup.sh")"
eq "ci.yml and release-ci.yml pull k6 with retries" "1 1" "$(count 'retry.sh 5 15 make load-pull' <"$ci") $(count 'retry.sh 5 15 make load-pull' <"$rel")"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "A test job of a part is never green without tests."
