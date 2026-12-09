#!/usr/bin/env bash
# Tests of test-report.sh (YAW-224) with sample surefire/failsafe XML, sample jobs of a run and a fake gh:
#   - totals per module, tests skipped one by one (<skipped/> with and without message), failures and errors;
#   - a test repeated in two artifacts (unit and functional) is counted once; the e2e artifact has no module folder;
#   - jobs: passed, skipped with the reason (release part, no stack change) and failed with the step;
#   - the comment is created when the marker is not there and updated (not duplicated) when it is.
set -euo pipefail

report=$(cd "$(dirname "$0")" && pwd)/test-report.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

has() { # <name> <text> <file>
  if grep -qF -- "$2" "$3"; then echo "PASS $1"; else echo "FAIL $1: '$2' not found"; sed 's/^/    /' "$3"; failures=$((failures + 1)); fi
}
hasnt() { # <name> <text> <file>
  if grep -qF -- "$2" "$3"; then echo "FAIL $1: '$2' found"; failures=$((failures + 1)); else echo "PASS $1"; fi
}

# --- sample reports -------------------------------------------------------------------------------------------------
r="$tmp/reports"
mkdir -p "$r/unit-test-reports/ms-donors/target/surefire-reports" \
  "$r/functional-test-reports/ms-donors/target/surefire-reports" \
  "$r/functional-test-reports/ms-donors/target/failsafe-reports" \
  "$r/functional-test-reports/yawar-platform/target/failsafe-reports" \
  "$r/e2e-test-reports"
cat >"$r/unit-test-reports/ms-donors/target/surefire-reports/TEST-a.DonorTest.xml" <<'XML'
<testsuite name="a.DonorTest" tests="3" failures="0" errors="0" skipped="1">
  <testcase classname="a.DonorTest" name="creates"/>
  <testcase classname="a.DonorTest" name="updates"/>
  <testcase classname="a.DonorTest" name="legacyRule"><skipped message="Disabled: waits for YAW-99"/></testcase>
</testsuite>
XML
cp "$r/unit-test-reports/ms-donors/target/surefire-reports/TEST-a.DonorTest.xml" \
  "$r/functional-test-reports/ms-donors/target/surefire-reports/"
cat >"$r/functional-test-reports/ms-donors/target/failsafe-reports/TEST-a.DonorIT.xml" <<'XML'
<testsuite name="a.DonorIT" tests="3">
  <testcase classname="a.DonorIT" name="hu01_sc1"/>
  <testcase classname="a.DonorIT" name="hu01_sc2"><failure message="expected 201 but was 500">stack</failure></testcase>
  <testcase classname="a.DonorIT" name="needsDocker"><skipped/></testcase>
</testsuite>
XML
cat >"$r/functional-test-reports/yawar-platform/target/failsafe-reports/TEST-b.OutboxIT.xml" <<'XML'
<testsuite name="b.OutboxIT" tests="2">
  <testcase classname="b.OutboxIT" name="publishes"/>
  <testcase classname="b.OutboxIT" name="broken"><error message="Connection refused | retry">trace</error></testcase>
</testsuite>
XML
cat >"$r/e2e-test-reports/TEST-c.GatewayE2E.xml" <<'XML'
<testsuite name="c.GatewayE2E" tests="1"><testcase classname="c.GatewayE2E" name="routes"/></testsuite>
XML

"$report" tests "$r" >"$tmp/tests.md"
has "totals ms-donors (dedupe: 3 unit + 3 IT)" "| ms-donors | 6 | 1 | 0 | 2 |" "$tmp/tests.md"
has "totals yawar-platform" "| yawar-platform | 2 | 0 | 1 | 0 |" "$tmp/tests.md"
has "e2e artifact without module folder" "| e2e | 1 | 0 | 0 | 0 |" "$tmp/tests.md"
has "skipped with its reason" "| ms-donors | surefire | DonorTest#legacyRule | Disabled: waits for YAW-99 |" "$tmp/tests.md"
has "skipped without reason" "| ms-donors | failsafe | DonorIT#needsDocker | (no reason: @Disabled or a failed assumption) |" "$tmp/tests.md"
has "skipped count" "Skipped tests (2)" "$tmp/tests.md"
has "failure listed" "DonorIT#hu01_sc2 | expected 201 but was 500" "$tmp/tests.md"
has "error listed, pipe escaped" 'Connection refused \| retry' "$tmp/tests.md"
"$report" tests "$r" --max-skipped 1 >"$tmp/tests1.md"
has "list is truncated" "and 1 more" "$tmp/tests1.md"
mkdir "$tmp/empty"
"$report" tests "$tmp/empty" >"$tmp/none.md"
has "no reports" "No test reports found." "$tmp/none.md"

# --- sample jobs ----------------------------------------------------------------------------------------------------
cat >"$tmp/jobs.jsonl" <<'JSON'
{"name":"scope","status":"completed","conclusion":"success","steps":[]}
{"name":"unit","status":"completed","conclusion":"success","steps":[]}
{"name":"functional","status":"completed","conclusion":"failure","steps":[{"name":"Set up job","conclusion":"success"},{"name":"Integration, acceptance and contract tests","conclusion":"failure"},{"name":"Test summary","conclusion":"success"}]}
{"name":"e2e","status":"completed","conclusion":"skipped","steps":[]}
{"name":"images","status":"completed","conclusion":"skipped","steps":[]}
{"name":"test-report","status":"in_progress","conclusion":null,"steps":[]}
JSON
"$report" jobs "$tmp/jobs.jsonl" --release-part false --stack false >"$tmp/jobs.md"
has "jobs counts" "2 passed, 1 failed, 2 skipped." "$tmp/jobs.md"
has "failed step" "| functional | failure | Integration, acceptance and contract tests |" "$tmp/jobs.md"
has "skipped: stack unchanged" "| e2e | no module of the e2e and load stack changed (changes output stack=false) |" "$tmp/jobs.md"
has "skipped: needed job" "| images | a job it needs did not succeed or was skipped |" "$tmp/jobs.md"
hasnt "report job itself is left out" "test-report" "$tmp/jobs.md"
"$report" jobs "$tmp/jobs.jsonl" --release-part true >"$tmp/part.md"
has "skipped: release part" "| e2e | part of the promotion to production" "$tmp/part.md"

# --- sticky comment (fake gh: GH_COMMENTS holds the id of the existing marker comment, if any) -------------------------
mkdir "$tmp/bin"
cat >"$tmp/bin/gh" <<'GH'
#!/usr/bin/env bash
echo "gh $*" >>"$GH_LOG"
case "$*" in
  *"--method PATCH"* | *"--method POST"*)
    for a in "$@"; do case "$a" in body=@*) cp "${a#body=@}" "$GH_BODY" ;; esac; done ;;
  *) [ -z "${GH_COMMENTS:-}" ] || echo "$GH_COMMENTS" ;;
esac
GH
chmod +x "$tmp/bin/gh"
export GH_LOG="$tmp/gh.log" GH_BODY="$tmp/posted.md"
echo "### body" >"$tmp/body.md"

: >"$GH_LOG"
PATH="$tmp/bin:$PATH" GH_COMMENTS= "$report" comment yawar-uce/Yawar-Backend 7 "$tmp/body.md" >"$tmp/out"
has "creates when no marker comment exists" "--method POST repos/yawar-uce/Yawar-Backend/issues/7/comments" "$GH_LOG"
has "marker is the first line" "<!-- yawar-test-report -->" "$GH_BODY"
has "body follows the marker" "### body" "$GH_BODY"

: >"$GH_LOG"
PATH="$tmp/bin:$PATH" GH_COMMENTS=4242 "$report" comment yawar-uce/Yawar-Backend 7 "$tmp/body.md" >"$tmp/out"
has "updates the existing comment" "--method PATCH repos/yawar-uce/Yawar-Backend/issues/comments/4242" "$GH_LOG"
hasnt "does not create a second one" "--method POST" "$GH_LOG"

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "All test-report checks passed."
