#!/usr/bin/env bash
# Every service that runs in a compose profile of its own next to the platform must be tested by the CI, not only built
# (YAW-383, YAW-392, YAW-412, YAW-423). For each one: it is a module that `unit` and `functional` select when it changes, `contracts` lints its
# files, the parts of a promotion to production test it, and a job of ci.yml builds it, starts it, makes its absence a
# failure and runs its end-to-end classes and its k6 script: `records`, or `analytics` for ms-analytics, whose ClickHouse
# does not fit next to MongoDB and the other services.
set -euo pipefail

cd "$(dirname "$0")/../.."
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
failures=0

ok() { # <name> <command...>: must succeed
  local name=$1
  shift
  if "$@" >"$tmp/out" 2>&1; then echo "PASS $name"; else echo "FAIL $name"; sed 's/^/    /' "$tmp/out"; failures=$((failures + 1)); fi
}
has() { # <fixed text> <file>
  grep -qF -- "$1" "$2" || { echo "not found: $1"; return 1; }
}
in_reactor() { sed '/<profiles>/,$d' pom.xml | grep -qF "<module>$1</module>" || { echo "$1 is not a module of the root pom"; return 1; }; }
plan() { # <module> -> kinds and modules of its part
  echo "$1/pom.xml" | .github/scripts/release-parts.sh test-plan
}
unit_and_functional() {
  local got
  got=$(plan "$1" | jq -r '[.[] | select(.modules == $m) | .kind] | join(",")' --arg m "$1")
  [ "$got" = unit,functional ] || { echo "the part with $1 gets: $(plan "$1")"; return 1; }
}

# A job of ci.yml, from its first line to the next job.
for name in records analytics; do
  awk -v first="  $name:" '$0 == first {on = 1; print; next} on && /^  [a-z-]+:$/ {exit} on {print}' \
    .github/workflows/ci.yml >"$tmp/job-$name"
done

service() { # <module> <profile> <prefix of its E2E classes> [job, records if not given]
  local module=$1 profile=$2 classes=$3 variable=${2^^} job=$tmp/job-${4:-records}
  ok "$module: unit and functional select it (module of the root pom)" in_reactor "$module"
  ok "$module: contracts lints its OpenAPI file" test -f "docs/openapi/$module.yaml"
  ok "$module: contracts validates its AsyncAPI file" test -f "docs/asyncapi/$module.yaml"
  ok "$module: a part of the promotion to production runs its unit and functional tests" unit_and_functional "$module"
  ok "$module: it has end-to-end classes" compgen -G "e2e-tests/src/test/java/ec/yawar/e2e/$classes*E2E.java"
  ok "$module: the job builds its image" grep -E "build-stack-images\.sh .*\b$module\b" "$job"
  ok "$module: the job starts its profile" has "--profile $profile" "$job"
  ok "$module: its absence is a failure in the job, not a skipped class" has "E2E_REQUIRE_$variable: 'true'" "$job"
  ok "$module: the job runs its end-to-end classes" has "$classes*E2E" "$job"
  ok "$module: make load-$profile exists" grep -q "^load-$profile:" load-tests/load.mk
  ok "$module: its k6 script exists" test -f "load-tests/$profile-load.js"
  ok "$module: the job runs its k6 script" has "load-$profile" "$job"
  ok "$module: the job reports the result of its k6 script" has "$profile-load" "$job"
}

service ms-traceability traceability Traceability
service ms-notifications notifications Notifications
ok "ms-notifications: the job starts Mailpit, where its mails end" has mailpit "$tmp/job-records"
service ms-campaigns campaigns Campaigns
ok "ms-campaigns: the job pulls MongoDB, where its campaigns are" grep -qE 'pull --quiet .*\bmongodb\b' "$tmp/job-records"
ok "ms-campaigns: the job starts MongoDB with the service" grep -qE '^ +([a-z-]+ )*mongodb ([a-z-]+ )*ms-campaigns$' "$tmp/job-records"
ok "yawar-platform-mongo: a part of the promotion to production runs its unit and functional tests" \
  unit_and_functional yawar-platform-mongo


# ms-analytics (YAW-423): a job of its own, with ClickHouse and without MongoDB. The forecast is trained on the
# fictitious demand, which has to be written before the tests ask for it.
service ms-analytics analytics Analytics analytics
ok "ms-analytics: its job pulls ClickHouse, where its history is" grep -qE 'pull --quiet .*\bclickhouse\b' "$tmp/job-analytics"
ok "ms-analytics: its job starts ClickHouse with the service" \
  grep -qE '^ +([a-z-]+ )*clickhouse ([a-z-]+ )*ms-analytics$' "$tmp/job-analytics"
ok "ms-analytics: make analytics-demo writes the fictitious demand" grep -q "^analytics-demo:" build.mk
ok "ms-analytics: its job writes the fictitious demand before the tests" awk '
  /make analytics-demo/ && !demo {demo = NR} /make e2e/ && !e2e {e2e = NR} END {exit !(demo && e2e && demo < e2e)}' "$tmp/job-analytics"
ok "ms-analytics: its job starts neither MongoDB nor the services of the job records" sh -c \
  'test -s "$0" && ! grep -qE "\b(mongodb|ms-campaigns|ms-notifications|ms-traceability)\b" "$0"' "$tmp/job-analytics"
ok "ms-analytics: the job records does not start ClickHouse" sh -c '! grep -q clickhouse "$0"' "$tmp/job-records"
ok "ms-analytics: the plan of a promotion says which job tests it end to end" sh -c \
  'echo ms-analytics/pom.xml | .github/scripts/release-parts.sh not-applicable | grep -q "job analytics"'

if [ "$failures" -gt 0 ]; then echo "$failures failed"; exit 1; fi
echo "all passed"
