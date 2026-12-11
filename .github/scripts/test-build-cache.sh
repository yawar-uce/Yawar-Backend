#!/usr/bin/env bash
# Guards the image build cache (YAW-246). A file that changes a cached layer but not the cache key leaves a stale cache
# that is never saved again, and every build then downloads Maven from Maven Central, which answers 429.
set -euo pipefail
cd "$(dirname "$0")/../.."

failures=0
fail() { echo "FAIL $1"; failures=$((failures + 1)); }

key="hashFiles('**/pom.xml', '**/Dockerfile', '**/.mvn/**', '**/mvnw')"
total=0
for workflow in .github/workflows/ci.yml .github/workflows/deploy.yml; do
  while IFS= read -r line; do
    total=$((total + 1))
    [[ $line == *"$key"* ]] || fail "$workflow: every buildx-stack key must be $key"
  done < <(grep -E '^\s+key: buildx-stack-' "$workflow")
done
[ "$total" -gt 0 ] || fail "no buildx-stack cache key found"

# The Maven jobs of ci and the qa tests of deploy retry the downloads that Maven Central answers with 429.
# They also read Central from its mirror (.mvn/ci-settings.xml): the 429 can stay for a runner address whatever the retries.
for workflow in .github/workflows/ci.yml .github/workflows/release-ci.yml .github/workflows/deploy.yml; do
  grep -qE '^  MAVEN_ARGS: -s \$\{\{ github\.workspace \}\}/\.mvn/ci-settings\.xml -Daether\.connector\.http\.retryHandler\.count=6$' "$workflow" ||
    fail "$workflow: set MAVEN_ARGS with the CI settings and retryHandler.count=6 at the top of the workflow"
done
grep -q '<mirrorOf>central</mirrorOf>' .mvn/ci-settings.xml || fail ".mvn/ci-settings.xml: mirror Maven Central"
grep -q 'storage-download.googleapis.com/maven2/' .mvn/ci-settings.xml || fail ".mvn/ci-settings.xml: the mirror is Google's"

for dockerfile in */Dockerfile; do
  grep -q 'mvnw' "$dockerfile" || continue
  grep -qE '^FROM [^ ]+-jdk[^ ]*@sha256:[0-9a-f]{64} AS build' "$dockerfile" ||
    fail "$dockerfile: pin the JDK image of the build stage by digest"
  # Up to the first run of the wrapper, only the wrapper itself is copied: nothing else may download Maven again.
  before=$(sed -n '/^RUN \.\/mvnw -v/q;p' "$dockerfile" | grep -E '^(COPY|ADD) ' || true)
  [ "$before" = $'COPY mvnw ./\nCOPY .mvn/wrapper .mvn/wrapper' ] ||
    fail "$dockerfile: copy only mvnw and .mvn/wrapper before 'RUN ./mvnw -v'"
done

[ "$failures" -eq 0 ] || { echo "$failures problem(s)"; exit 1; }
echo "Image build cache: keys and Dockerfiles are consistent ($total keys)."
