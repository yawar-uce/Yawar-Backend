#!/usr/bin/env bash
# Tests of release-parts.sh (YAW-29) in a throw-away repository with a fake gh:
#   - the plan: the files that qa has and production lacks, in the order of the groups (CI, Maven and docs, Terraform, ...),
#     cut in parts of 40 to 50 files that never mix up or lose a file; what each part deploys; the last part is the merge
#     from qa; the numbers go on from the parts already in production;
#   - make release-part brings the files (and the deletions) of its part;
#   - the guard passes with a part identical to qa and fails when one file differs from qa, when a file is not in qa,
#     when qa deleted a file the part keeps, when there are more than 50 files and when qa has no successful deployment;
#   - the deployment mode and the version: the parts are never tagged, the merge from qa gets v1.0.0;
#   - what a part tests follows the files it touches, and ci.yml honours it;
#   - the notes of the first release list the parts.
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

# gh: `run list` answers FAKE_QA_RUN (a run id, or nothing), `api .../pulls` answers FAKE_PR_REFS ("<head branch> <number>"
# lines) and `api .../files` answers FAKE_PR_FILES (the files of a pull request).
cat >"$tmp/gh" <<'EOF'
#!/usr/bin/env bash
case $1 in
  run) printf '%s' "${FAKE_QA_RUN:-}" ;;
  api) case $2 in
         */files) printf '%s\n' "${FAKE_PR_FILES:-}" ;;
         *) printf '%s' "${FAKE_PR_REFS:-}" ;;
       esac ;;
esac
EOF
chmod +x "$tmp/gh"
export GH="$tmp/gh" QA_REF=qa PRODUCTION_REF=production NO_FETCH=1 GITHUB_REPOSITORY=yawar-uce/Yawar-Backend
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=t@example.com
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=t@example.com

# --- the repository: production is far behind qa. The sizes of the groups are those of the real promotion (447 files). ---
mk() { # <dir> <number of files> [pom]: <number> files in <dir>, one of them a pom.xml when asked
  local dir=$1 n=$2 i
  mkdir -p "$dir"
  if [ "${3:-}" = pom ]; then echo new >"$dir/pom.xml"; n=$((n - 1)); fi
  for ((i = 1; i <= n; i++)); do echo new >"$dir/f$i.txt"; done
}

git init -q -b production "$tmp/repo"
cd "$tmp/repo"
mkdir -p infra api-gateway
echo old >infra/old.tf
echo old >api-gateway/f1.txt
echo old >pom.xml
git add -A && git commit -qm base
git switch -q -c qa
mk .github/scripts 33
mk .github/workflows 5
mk .github/rulesets 2
echo new >.github/pull_request_template.md
for f in pom.xml Makefile mvnw mvnw.cmd README.md CHANGELOG.md build.mk redocly.yaml .gitignore .editorconfig .gitattributes; do echo new >"$f"; done
mk .mvn 2
mk docs 9
mk load-tests 4
mk infra/terraform 33
mk deploy/aws 10
mk deploy/local 5
mk deploy/kind 8
mk api-gateway 53 pom
mk config-server 14 pom
mk discovery-service 12 pom
mk e2e-tests 11 pom
mk deploy/n8n 7
mk deploy/ad 10
mk yawar-platform 53 pom
mk deploy/helm 40
mk deploy/keycloak 8
mk ms-donors 115 pom
git rm -q infra/old.tf
git add -A && git commit -qm qa
git switch -q production
export FAKE_QA_RUN=4242

total=$(git diff --name-only qa production | wc -l)
eq "qa has 447 files that production lacks (the deleted one included)" 447 "$total"

staged() { git diff --cached --name-only | paste -sd, -; }
size() { git diff --cached --name-only | wc -l; }

# --- the plan ---
count_out=$("$parts" count)
list_out=$("$parts" list)
eq "447 files make 10 parts" 10 "$(wc -l <<<"$list_out")"
eq "the sizes add up to every file" 447 "$(awk -F'\t' '{s += $2} END {print s}' <<<"$list_out")"
eq "every part has 40 to 50 files" 0 "$(awk -F'\t' '$2 < 40 || $2 > 50' <<<"$list_out" | wc -l)"
eq "no part is planned over 48" 0 "$(awk -F'\t' '$2 > 48' <<<"$list_out" | wc -l)"
eq "the table says how many files each part has" 10 "$(grep -cE '^[0-9]+ of 10 +4[0-9] ' <<<"$count_out")"
eq "only Terraform and the platform deploy, the last part is the merge from qa" "3:terraform,8:platform,10:full" \
  "$(awk -F'\t' '$3 != "verify" {printf "%s%s:%s", s, $1, $3; s = ","}' <<<"$list_out")"
eq "the first part is CI" "CI + root Maven, docs and load-tests" "$(awk -F'\t' '$1 == 1 {print $4}' <<<"$list_out")"
eq "part 3 completes Terraform and starts api-gateway" "Terraform, local and kind + api-gateway" "$(awk -F'\t' '$1 == 3 {print $4}' <<<"$list_out")"
eq "part 8 completes Helm and Keycloak" "Helm and Keycloak + ms-donors" "$(awk -F'\t' '$1 == 8 {print $4}' <<<"$list_out")"
eq "the title of a part" "🚀 release(production): part 3 of 10 — Terraform, local and kind + api-gateway" "$("$parts" title 3)"
no "there is no title for a part that does not exist" "$parts" title 11

# Every part is a branch: its files are staged (and nothing else), the parts never share a file and together they are qa.
: >"$tmp/all"
for n in 1 2 3 4 5 6 7 8 9; do
  "$parts" create "$n" >/dev/null
  eq "part $n stages as many files as the plan says" "$(awk -F'\t' -v n="$n" '$1 == n {print $2}' <<<"$list_out")" "$(size)"
  git diff --cached --name-only >"$tmp/part-$n"
  cat "$tmp/part-$n" >>"$tmp/all"
  git reset -q --hard
  git switch -q production
  git branch -q -D "release/production-$n"
done
git diff --name-only qa production | sort >"$tmp/diff"
sort "$tmp/all" >"$tmp/all-sorted"
eq "the parts have no file in common" 0 "$(uniq -d "$tmp/all-sorted" | wc -l)"
eq "the parts carry only files that qa and production differ in" 0 "$(comm -13 "$tmp/diff" "$tmp/all-sorted" | wc -l)"
eq "the last part is what is left" 44 "$(comm -23 "$tmp/diff" "$tmp/all-sorted" | wc -l)"
eq "all the CI is in part 1" "41 0" "$(grep -c '^\.github/' "$tmp/part-1") $(cat "$tmp"/part-[2-9] | grep -c '^\.github/' || true)"
eq "Terraform, local and kind are complete in part 3" 57 "$(cat "$tmp/part-1" "$tmp/part-2" "$tmp/part-3" | grep -cE '^(infra|deploy/(aws|local|kind))/')"
eq "ms-donors does not start before part 8" 0 "$(cat "$tmp"/part-[1-7] | grep -c '^ms-donors/' || true)"

# --- what a part tests follows the files it touches ---
jobs() { printf '%s\n' "$@" | "$parts" test-jobs; }
modules() { printf '%s\n' "$@" | "$parts" test-modules; }
eq "CI files: scripts and contracts, no Java" ",security,contracts,:" "$(jobs .github/ci.yml):$(modules .github/ci.yml)"
eq "root files and docs count as CI" ",security,contracts,:" "$(jobs pom.xml docs/a.md):$(modules pom.xml docs/a.md)"
eq "Terraform files: terraform" ",terraform,:" "$(jobs infra/terraform/main.tf deploy/aws/a.sh):$(modules infra/terraform/main.tf)"
eq "a Java module: unit, functional, e2e and load" ",unit,functional,e2e,load,:api-gateway" "$(jobs api-gateway/pom.xml):$(modules api-gateway/pom.xml)"
eq "several modules are tested together" "config-server,discovery-service" "$(modules config-server/a discovery-service/b)"
eq "e2e-tests has its own job, not a module" ",e2e,load,:" "$(jobs e2e-tests/pom.xml):$(modules e2e-tests/pom.xml)"
eq "Helm and Keycloak" ",helm,keycloak,e2e,load," "$(jobs deploy/helm/a deploy/keycloak/b)"
eq "AD is checked by the Keycloak job" ",keycloak," "$(jobs deploy/ad/a)"
eq "a file with nothing to test still has the security job" ",security," "$(jobs deploy/n8n/a)"
eq "a folder that is not a module in qa is not a module" "" "$(modules docs/a.md deploy/helm/a ms-new/a)"
eq "the order of the parts does not matter, the files do" "$(jobs ms-donors/a deploy/helm/b)" ",unit,functional,helm,e2e,load,"
eq "part 1 tests CI" ",security,contracts,:" "$("$parts" test-jobs <"$tmp/part-1"):$("$parts" test-modules <"$tmp/part-1")"
eq "part 3 tests api-gateway and Terraform" ",terraform,unit,functional,e2e,load,:api-gateway" "$("$parts" test-jobs <"$tmp/part-3"):$("$parts" test-modules <"$tmp/part-3")"
eq "part 4 tests api-gateway and config-server" "api-gateway,config-server" "$("$parts" test-modules <"$tmp/part-4")"
eq "part 8 tests the chart, Keycloak and ms-donors" ",unit,functional,helm,keycloak,e2e,load,:ms-donors" "$("$parts" test-jobs <"$tmp/part-8"):$("$parts" test-modules <"$tmp/part-8")"
for n in 1 2 3 4 5 6 7 8 9; do
  eq "part $n has jobs to run" 1 "$("$parts" test-jobs <"$tmp/part-$n" | grep -c '^,.*,$')"
done

# --- make release-part ---
"$parts" create 1 >/dev/null
eq "part 1 starts from production" "$(git rev-parse production)" "$(git rev-parse HEAD)"
eq "part 1 brings the file of qa" "new" "$(cat .github/scripts/f1.txt)"
git commit -qm "$("$parts" title 1)"
ok "the guard passes with a part identical to qa" "$parts" verify HEAD
git switch -q production
no "creating a part twice is refused" "$parts" create 1
git merge -q --no-ff release/production-1 -m "Merge pull request #11 from yawar-uce/release/production-1"
eq "the merged part is counted (merge commit)" "2 of 10" "$("$parts" count | sed -n 3p | cut -c1-7)"
no "a part already in production is refused" "$parts" create 1
no "the last part is the merge from qa, not a branch" "$parts" create 10
no "part 0 is not a branch" "$parts" create 0
no "a part that does not exist is refused" "$parts" create 11

"$parts" create 2 >/dev/null
eq "part 2 has what the plan says after part 1 is merged" "45" "$(size)"
git commit -qm "$("$parts" title 2)"
git switch -q production
git merge -q --ff-only release/production-2
eq "the merged part is counted (rebase and merge)" "3 of 10" "$("$parts" count | sed -n 3p | cut -c1-7)"
eq "the plan keeps its ten parts after two are merged" 10 "$(awk -F'\t' 'END {print $1}' <<<"$("$parts" list)")"
eq "the parts that are left add up to what production lacks" "$(git diff --name-only qa production | wc -l)" "$("$parts" list | awk -F'\t' '{s += $2} END {print s}')"

"$parts" create 3 >/dev/null
eq "part 3 removes what qa removed" "" "$(git ls-files infra/old.tf)"
ok "the guard passes when the part deletes what qa deleted" "$parts" verify HEAD
git commit -qm "$("$parts" title 3)"

# --- the guard ---
echo other >infra/terraform/f1.txt
git commit -qam "different from qa"
no "the guard fails when a file differs from qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-bad
echo extra >api-gateway/Extra.java
git add -A && git commit -qm "file that qa does not have"
no "the guard fails when a file is not in qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-keeps-deleted
echo changed >infra/old.tf
git add -A && git commit -qm "keeps a file that qa deleted, changed"
no "the guard fails when qa deleted the file and the part changes it" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-big
git diff --name-only --diff-filter=A production qa -- yawar-platform ms-donors | head -51 | xargs git checkout qa --
git commit -qm "51 files"
no "the guard fails over 50 files" "$parts" verify HEAD
git switch -q production
git switch -q -c release/production-fifty
git diff --name-only --diff-filter=A production qa -- yawar-platform | head -50 | xargs git checkout qa --
git commit -qm "50 files"
ok "the guard passes with 50 files" "$parts" verify HEAD
FAKE_QA_RUN= no "the guard fails without a successful qa deployment" "$parts" verify HEAD
ok "the guard passes again with the deployment" "$parts" verify HEAD
git switch -q production

# The last part is a PR from qa: before the first release it must fit in a part.
no "qa into production over 50 files is refused before the first release" "$parts" check-size qa
git tag -a v0.0.1 -m test qa
ok "qa into production has no limit once there is a version" "$parts" check-size qa
git tag -d v0.0.1 >/dev/null

# --- deployment mode and tag: files the part touches, from its pull request ---
sha=$(git rev-parse qa) # a commit whose files are the ones of qa: every group in it is complete
mode() { FAKE_PR_REFS=$1 FAKE_PR_FILES=$2 "$parts" mode "${3:-$sha}"; }
eq "a part that completes Terraform applies it" "terraform 3 12" "$(mode 'release/production-3 12' $'infra/terraform/f1.txt\napi-gateway/f1.txt')"
eq "a part that completes the chart and Keycloak deploys the platform" "platform 8 13" "$(mode 'release/production-8 13' $'deploy/helm/f1.txt\nms-donors/f1.txt')"
eq "the platform includes Terraform: it applies it anyway" "platform 8 14" "$(mode 'release/production-8 14' $'infra/terraform/f1.txt\ndeploy/keycloak/f1.txt')"
eq "a part of one service only verifies" "verify 4 15" "$(mode 'release/production-4 15' 'api-gateway/f1.txt')"
eq "a CI part only verifies" "verify 1 16" "$(mode 'release/production-1 16' '.github/scripts/f1.txt')"
eq "a part that does not complete Terraform only verifies" "verify 2 17" \
  "$(mode 'release/production-2 17' 'infra/terraform/f1.txt' "$(git rev-parse production)")"
eq "a part number above 9 is a part" "verify 12 18" "$(mode 'release/production-12 18' 'ms-donors/f1.txt')"
eq "the merge from qa is the normal flow" "full - -" "$(mode 'qa 5' '')"
eq "no pull request is the normal flow (it needs the files of a qa run)" "full - -" "$(mode '' '')"

mode_sha=$sha
for n in 1 2 3 9 12; do
  eq "part $n gets no tag" "" "$(FAKE_PR_REFS="release/production-$n 9" "$parts" release-version "$mode_sha" 2>/dev/null)"
done
eq "the merge from qa gets the first version" "v1.0.0" "$(FAKE_PR_REFS='qa 5' "$parts" release-version "$mode_sha")"
git tag -a v1.0.0 -m v1.0.0 "$mode_sha"
eq "a tagged commit is not tagged twice" "" "$(FAKE_PR_REFS='qa 5' "$parts" release-version "$mode_sha")"
git tag -d v1.0.0 >/dev/null

# What a qa run must have unchanged to verify a deployment.
eq "Terraform is verified with its whole group" "infra/,deploy/aws/,deploy/local/,deploy/kind/" "$("$parts" verify-paths terraform | paste -sd, -)"
eq "the platform is verified with the code of its services and the chart" \
  "api-gateway,config-server,discovery-service,yawar-platform,deploy/helm/,deploy/keycloak/" "$("$parts" verify-paths platform | paste -sd, -)"
eq "a part is verified with its own files" ":(literal)api-gateway/f1.txt,:(literal)api-gateway/f2.txt" \
  "$(FAKE_PR_FILES=$'api-gateway/f1.txt\napi-gateway/f2.txt' "$parts" verify-paths verify 7 | paste -sd, -)"

# --- ci: the PR of a part and the push that merges it build nothing on their own commit ---
repo=$GITHUB_REPOSITORY
scope() { FAKE_PR_REFS=${FAKE_PR_REFS:-} "$parts" ci-scope "$@"; }
for n in 1 2 3 9 10 25; do
  eq "ci skips the PR of part $n" true "$(scope pull_request production "release/production-$n" "$repo" "1/merge" "$sha")"
done
eq "ci runs for release/production-0" false "$(scope pull_request production release/production-0 "$repo" 1/merge "$sha")"
eq "ci runs for release/production-01" false "$(scope pull_request production release/production-01 "$repo" 1/merge "$sha")"
eq "ci runs for release/production-x" false "$(scope pull_request production release/production-x "$repo" 1/merge "$sha")"
eq "ci runs for a part from a fork" false "$(scope pull_request production release/production-3 someone/Yawar-Backend 1/merge "$sha")"
eq "ci runs for a release branch into dev" false "$(scope pull_request dev release/production-3 "$repo" 1/merge "$sha")"
eq "ci runs for qa into production" false "$(scope pull_request production qa "$repo" 1/merge "$sha")"
eq "ci runs for a feature PR into dev" false "$(scope pull_request dev feature/YAW-1-x "$repo" 1/merge "$sha")"
eq "ci skips the push that merged a part" true "$(FAKE_PR_REFS='release/production-4 7' scope push '' '' '' production "$sha")"
eq "ci skips the push of part 12" true "$(FAKE_PR_REFS='release/production-12 7' scope push '' '' '' production "$sha")"
eq "ci runs for the push that merged qa" false "$(FAKE_PR_REFS='qa 7' scope push '' '' '' production "$sha")"
eq "ci runs for a push without pull request" false "$(FAKE_PR_REFS= scope push '' '' '' production "$sha")"
eq "ci runs for a push to dev" false "$(FAKE_PR_REFS='release/production-4 7' scope push '' '' '' dev "$sha")"
eq "ci runs for a push to qa" false "$(FAKE_PR_REFS='release/production-4 7' scope push '' '' '' qa "$sha")"

part() { "$parts" ci-part "$@"; }
for n in 1 2 3 9 10 25; do
  eq "ci tests part $n" "$n" "$(part pull_request production "release/production-$n" "$repo")"
done
eq "ci tests no part for release/production-0" "" "$(part pull_request production release/production-0 "$repo")"
eq "ci tests no part from a fork" "" "$(part pull_request production release/production-3 someone/Yawar-Backend)"
eq "ci tests no part into dev" "" "$(part pull_request dev release/production-3 "$repo")"
eq "ci tests no part for qa into production" "" "$(part pull_request production qa "$repo")"
eq "ci tests no part again on the push that merged it" "" "$(part push '' '' '')"

# The qa commit: the one of qa, with a successful qa deployment.
eq "the qa commit is the one of qa" "$(git rev-parse qa)" "$("$parts" qa-sha)"
FAKE_QA_RUN= no "no qa commit without a successful qa deployment" "$parts" qa-sha
eq "the files of a pull request come from the API" $'a\nb' "$(FAKE_PR_FILES=$'a\nb' "$parts" pr-files 3)"

# The gate of a part: every job of the part succeeded (a skipped or missing one does not count).
ok "gate passes with every job of the part" "$parts" part-gate ,unit,functional, unit=success functional=success security=skipped
no "gate fails when a job fails" "$parts" part-gate ,unit,functional, unit=success functional=failure
no "gate fails when a job of the part was skipped" "$parts" part-gate ,unit,functional, unit=success functional=skipped
no "gate fails when a job of the part is missing" "$parts" part-gate ,terraform, unit=success
no "gate fails when the part has no job" "$parts" part-gate '' unit=success

# The workflows honour it: only the scope job runs without a condition.
ci_yml=$scripts/../workflows/ci.yml
job_text() { awk -v j="$1" '$0 == "  " j ":" {on = 1; next} on && /^  [a-z0-9-]+:$/ {exit} on' "$ci_yml"; }
count() { grep -cF -- "$1" || true; } # lines that contain the text, 0 when none
eq "ci.yml: only the scope job has no needs" "scope" \
  "$(awk '/^jobs:/ {j = 1; next} j && /^  [a-z0-9-]+:$/ {if (name != "" && !n) print name; name = $1; n = 0; next} j && /^    needs:/ {n = 1} END {if (name != "" && !n) print name}' "$ci_yml" | tr -d ':')"
for job in security terraform contracts; do
  eq "ci.yml: $job is skipped for the merge of a part" 1 "$(job_text "$job" | count "needs.scope.outputs.release_part != 'true'")"
done
# Every job that a part can need exists, checks out the qa commit and reaches the gate.
for job in security contracts terraform unit functional helm keycloak e2e load; do
  eq "ci.yml: job $job tests the qa commit" 1 "$(job_text "$job" | count 'ref: ${{ needs.scope.outputs.qa_sha }}')"
  upper=$(printf '%s' "$job" | tr a-z A-Z)
  eq "ci.yml: job $job reaches the gate" "1 1" \
    "$(job_text ci | count "$upper: \${{ needs.$job.result }}") $(job_text ci | count "$job=\"\$$upper\"")"
done
eq "ci.yml: the gate depends on scope and on the jobs of the parts" 1 \
  "$(count '    needs: [scope, security, unit, functional, terraform, contracts, helm, keycloak, e2e, load]' <"$ci_yml")"
eq "ci.yml: the jobs of a part come from the files of its pull request" "1 1 1" \
  "$(job_text scope | count 'files=$($parts pr-files "$PR")') $(job_text scope | count 'jobs=$($parts test-jobs <<<"$files")') $(job_text scope | count 'modules=$($parts test-modules <<<"$files")')"
eq "ci.yml: the stack of a part comes from its job list" 1 "$(job_text changes | count 'if [[ $PART_JOBS == *,e2e,* ]]; then stack=true; fi')"
eq "ci.yml: e2e and load say no aplica in a part that has no Java" 2 "$(count 'no aplica en la parte $TEST_PART' <"$ci_yml")"
eq "ci.yml: keycloak runs test_realm.py with idp-mock and the AD federation" "1 1" \
  "$(job_text keycloak | count 'make ad-federation-check') $(job_text keycloak | count 'profile ad --profile idp-mock')"
eq "ci.yml: the summary says where the tests of a part ran" 1 \
  "$(count 'pruebas ejecutadas sobre qa $QA_SHA, módulos de la parte $TEST_PART' <"$ci_yml")"
eq "ci.yml: a part does not use -amd" 2 "$(count 'elif [ -n "$PART" ]; then select=(-pl "$MODULES" -am);' <"$ci_yml")"
eq "ci.yml: the results of every kind of test are published" "1 1 1 1" \
  "$(count 'name: unit results' <"$ci_yml") $(count 'name: functional results' <"$ci_yml") $(count 'name: e2e results' <"$ci_yml") $(count 'name: load (k6) results' <"$ci_yml")"
workflows=$scripts/../workflows
eq "deploy.yml: the files of the part and the mode choose what qa run verifies them" "1 1" \
  "$(count 'release-parts.sh verify-paths verify "$PR"' <"$workflows/deploy.yml") $(count 'release-parts.sh verify-paths "$MODE" "$PR"' <"$workflows/deploy.yml")"
eq "branch-guard.yml: any part number, at most 50 files" "1 1" \
  "$(count '^release/production-[1-9][0-9]*$' <"$workflows/branch-guard.yml") $(count 'release-parts.sh" check-size HEAD' <"$workflows/branch-guard.yml")"

# --- notes of the first release ---
notes=$("$scripts/release-notes.sh" production v1.0.0)
eq "the notes name the parts of the promotion" "### Promotion to production in 10 parts" "$(grep '^### Promotion' <<<"$notes")"
eq "the notes list the merged parts and the last one" "3" "$(grep -c '^- Part [0-9]* of 10' <<<"$notes")"
eq "the notes link the PR of a merged part" "- Part 1 of 10: CI + root Maven, docs and load-tests, [#11](https://github.com/$GITHUB_REPOSITORY/pull/11)" "$(grep '^- Part 1 of' <<<"$notes")"
eq "the notes end with the part of the tag" "- Part 10 of 10: qa → production, with the tag and the Release" "$(grep '^- Part 10 of' <<<"$notes")"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "All release part checks passed."
