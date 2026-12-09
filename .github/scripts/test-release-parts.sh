#!/usr/bin/env bash
# Tests of release-parts.sh (YAW-29) in a throw-away repository with a fake gh:
#   - the guard passes with a subset identical to qa and fails when one file differs from qa, when a file is not in qa,
#     when qa deleted a file the part keeps, and when qa has no successful deployment;
#   - make release-part brings the files (and the deletions) of its part;
#   - the deployment mode and the version: parts 1 to 7 are never tagged, the merge from qa gets v1.0.0;
#   - the notes of the first release cover the 8 parts.
set -euo pipefail

parts=$(cd "$(dirname "$0")" && pwd)/release-parts.sh
scripts=$(dirname "$parts")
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

# gh: `run list` answers FAKE_QA_RUN (a run id, or nothing), `api` answers FAKE_PR_REFS (head branches of the PRs).
cat >"$tmp/gh" <<'EOF'
#!/usr/bin/env bash
case $1 in
  run) printf '%s' "${FAKE_QA_RUN:-}" ;;
  api) printf '%s' "${FAKE_PR_REFS:-}" ;;
esac
EOF
chmod +x "$tmp/gh"
export GH="$tmp/gh" QA_REF=qa PRODUCTION_REF=production NO_FETCH=1 GITHUB_REPOSITORY=yawar-uce/Yawar-Backend
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=t@example.com
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=t@example.com

git init -q -b production "$tmp/repo"
cd "$tmp/repo"
donors=ms-donors/src/main/java/ec/yawar/donors
mkdir -p api-gateway deploy/helm infra $donors/domain $donors/application/port
echo old >$donors/domain/Donor.java
echo old >$donors/application/port/DonorRepository.java
echo old >$donors/application/GetOrCreateDonorUseCase.java
echo old >api-gateway/Gateway.java
echo old >deploy/helm/values.yaml
echo keep >infra/main.tf
echo old >pom.xml
git add -A && git commit -qm base
git switch -q -c qa
echo new >api-gateway/Gateway.java
echo new >deploy/helm/values.yaml
echo new >pom.xml
echo new >$donors/domain/Donor.java
echo new >$donors/application/port/DonorRepository.java
echo new >$donors/application/GetOrCreateDonorUseCase.java
git rm -q infra/main.tf
git commit -qam qa
git switch -q production
export FAKE_QA_RUN=4242

part_branch() { # <n>: creates the branch of a part and commits it
  git switch -q production
  "$parts" create "$1" >/dev/null
  git commit -qm "part $1"
}
staged() { git diff --cached --name-only | paste -sd, -; }

# --- make release-part ---
"$parts" create 3 >/dev/null
eq "part 3 stages its files" "api-gateway/Gateway.java" "$(staged)"
eq "part 3 starts from production" "$(git rev-parse production)" "$(git rev-parse HEAD)"
eq "part 3 brings the file of qa" "new" "$(cat api-gateway/Gateway.java)"
git commit -qm "part 3"
ok "the guard passes with a subset identical to qa" "$parts" verify HEAD

git switch -q production
"$parts" create 1 >/dev/null
eq "part 1 brings the files of the root and not the folders of other parts" "pom.xml" "$(staged)"
git commit -qm "part 1"
ok "the guard passes with the root files" "$parts" verify HEAD

part_branch 2
eq "part 2 removes what qa removed" "" "$(git ls-files infra)"
ok "the guard passes when the part deletes what qa deleted" "$parts" verify HEAD

git switch -q production
"$parts" create 7 >/dev/null
eq "part 7 brings the domain and the application ports, not the use cases" \
  "$donors/application/port/DonorRepository.java,$donors/domain/Donor.java" "$(staged)"
git commit -qm "part 7"
ok "the guard passes with part 7" "$parts" verify HEAD

no "creating a part twice is refused" "$parts" create 2
git switch -q production
no "part 8 is not a branch" "$parts" create 8
no "part 0 is not a branch" "$parts" create 0

# --- the guard ---
git switch -q release/production-3
echo other >api-gateway/Gateway.java
git commit -qam "different from qa"
no "the guard fails when a file differs from qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-bad
echo extra >api-gateway/Extra.java
git add -A && git commit -qm "file that qa does not have"
no "the guard fails when a file is not in qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-keeps-deleted
echo changed >infra/main.tf
git commit -qam "keeps a file that qa deleted, changed"
no "the guard fails when qa deleted the file and the part changes it" "$parts" verify HEAD

git switch -q release/production-2
FAKE_QA_RUN= no "the guard fails without a successful qa deployment" "$parts" verify HEAD
ok "the guard passes again with the deployment" "$parts" verify HEAD

# --- deployment mode and tag ---
sha=$(git rev-parse HEAD)
mode() { FAKE_PR_REFS=$1 "$parts" mode "$sha"; }
eq "part 1 only verifies" "verify 1" "$(mode release/production-1)"
eq "part 2 is Terraform" "terraform 2" "$(mode release/production-2)"
eq "part 3 only verifies" "verify 3" "$(mode release/production-3)"
eq "part 6 deploys the platform" "platform 6" "$(mode release/production-6)"
eq "part 7 only verifies" "verify 7" "$(mode release/production-7)"
eq "the merge from qa is the normal flow" "full -" "$(mode qa)"
eq "no pull request is the normal flow (it needs the files of a qa run)" "full -" "$(mode '')"

for n in 1 2 3 4 5 6 7; do
  eq "part $n gets no tag" "" "$(FAKE_PR_REFS=release/production-$n "$parts" release-version "$sha" 2>/dev/null)"
done
eq "part 8 (merge from qa) gets the first version" "v1.0.0" "$(FAKE_PR_REFS=qa "$parts" release-version "$sha")"
git tag -a v1.0.0 -m v1.0.0 "$sha"
eq "a tagged commit is not tagged twice" "" "$(FAKE_PR_REFS=qa "$parts" release-version "$sha")"
git tag -d v1.0.0 >/dev/null

# --- ci: the parts build and test nothing ---
repo=$GITHUB_REPOSITORY
scope() { FAKE_PR_REFS=${FAKE_PR_REFS:-} "$parts" ci-scope "$@"; }
for n in 1 2 3 4 5 6 7; do
  eq "ci skips the PR of part $n" true "$(scope pull_request production "release/production-$n" "$repo" "1/merge" "$sha")"
done
eq "ci runs for release/production-8" false "$(scope pull_request production release/production-8 "$repo" 1/merge "$sha")"
eq "ci runs for release/production-0" false "$(scope pull_request production release/production-0 "$repo" 1/merge "$sha")"
eq "ci runs for a part from a fork" false "$(scope pull_request production release/production-3 someone/Yawar-Backend 1/merge "$sha")"
eq "ci runs for a release branch into dev" false "$(scope pull_request dev release/production-3 "$repo" 1/merge "$sha")"
eq "ci runs for qa into production" false "$(scope pull_request production qa "$repo" 1/merge "$sha")"
eq "ci runs for a feature PR into dev" false "$(scope pull_request dev feature/YAW-1-x "$repo" 1/merge "$sha")"
eq "ci skips the push that merged a part" true "$(FAKE_PR_REFS=release/production-4 scope push '' '' '' production "$sha")"
eq "ci skips the push of part 2" true "$(FAKE_PR_REFS=release/production-2 scope push '' '' '' production "$sha")"
eq "ci runs for the push that merged qa" false "$(FAKE_PR_REFS=qa scope push '' '' '' production "$sha")"
eq "ci runs for a push without pull request" false "$(FAKE_PR_REFS= scope push '' '' '' production "$sha")"
eq "ci runs for a push to dev" false "$(FAKE_PR_REFS=release/production-4 scope push '' '' '' dev "$sha")"
eq "ci runs for a push to qa" false "$(FAKE_PR_REFS=release/production-4 scope push '' '' '' qa "$sha")"

# The workflow honours it: only the scope job runs without a condition, and the gate accepts the skipped jobs.
ci_yml=$scripts/../workflows/ci.yml
eq "ci.yml: only the scope job has no needs" "scope" \
  "$(awk '/^jobs:/ {j = 1; next} j && /^  [a-z0-9-]+:$/ {if (name != "" && !n) print name; name = $1; n = 0; next} j && /^    needs:/ {n = 1} END {if (name != "" && !n) print name}' "$ci_yml" | tr -d ':')"
for job in changes security terraform contracts; do
  eq "ci.yml: $job is skipped for a part" 1 \
    "$(awk -v j="$job" '$0 == "  " j ":" {on = 1; next} on && /^  [a-z0-9-]+:$/ {exit} on && /needs.scope.outputs.release_part != .true./ {print 1; exit}' "$ci_yml")"
done
eq "ci.yml: the gate depends on scope" 1 "$(grep -c '^    needs: \[scope, security, unit, functional\]' "$ci_yml")"

# --- notes of the first release ---
notes=$("$scripts/release-notes.sh" "$sha" v1.0.0)
eq "the first release notes cover the 8 parts" "8" "$(grep -c '^- Part [1-8] ' <<<"$notes")"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "All release part checks passed."
