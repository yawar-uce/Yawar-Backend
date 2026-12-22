#!/usr/bin/env bash
# Tests of release-parts.sh (YAW-29) in a throw-away repository with a fake gh:
#   - the plan: the files that qa has and production lacks, one part per group (base and infrastructure, platform
#     services, ms-donors, ms-appointments, ms-cold-chain) whatever its size, so a module is never split; the parts never
#     share a file of their own or lose one; what each part deploys; the last group is the merge from qa;
#   - the numbers: a group keeps its number when other parts are merged first, in any order, and they go on from the parts
#     that were cut by size before this plan;
#   - every part carries the workflow and the script that test it while production has older ones;
#   - make release-part brings the files (and the deletions) of its part;
#   - the pull requests to dev that a part brings, by type;
#   - the guard passes with a part identical to qa, whatever its size, and fails when one file differs from qa, when a
#     file is not in qa, when qa deleted a file the part keeps and when qa has no successful deployment; the pull request
#     from qa may only carry the files of the last group before the first release;
#   - the deployment mode and the version: Terraform and the platform are deployed by the part that completes them,
#     whichever it is; the parts are never tagged, the merge from qa gets v1.0.0;
#   - what a part tests depends only on its files (test-plan), a job that does not apply is not created, and a part
#     without tests fails; release-ci.yml honours it;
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
export SIZE_PARTS=0 # no part was cut by size in this repository (the last scenario has three)
export GIT_CONFIG_GLOBAL=/dev/null GIT_CONFIG_SYSTEM=/dev/null GIT_AUTHOR_NAME=test GIT_AUTHOR_EMAIL=t@example.com
export GIT_COMMITTER_NAME=test GIT_COMMITTER_EMAIL=t@example.com

# --- the repository: production is far behind qa. The sizes of the first groups are those of the real promotion. ---
mk() { # <dir> <number of files> [pom]: <number> files in <dir>, one of them a pom.xml when asked
  local dir=$1 n=$2 i
  mkdir -p "$dir"
  if [ "${3:-}" = pom ]; then echo new >"$dir/pom.xml"; n=$((n - 1)); fi
  for ((i = 1; i <= n; i++)); do echo new >"$dir/f$i.txt"; done
}

git init -q -b production "$tmp/repo"
cd "$tmp/repo"
mkdir -p infra api-gateway .github/workflows .github/scripts
echo old >infra/old.tf
echo old >api-gateway/f1.txt
echo old >pom.xml
echo old >.github/workflows/release-ci.yml
echo old >.github/scripts/release-parts.sh
git add -A && git commit -qm base
git switch -q -c qa
mk .github/scripts 32
mk .github/workflows 4
mk .github/rulesets 2
echo new >.github/pull_request_template.md
echo new >.github/workflows/release-ci.yml
echo new >.github/scripts/release-parts.sh
for f in pom.xml Makefile mvnw mvnw.cmd README.md CHANGELOG.md build.mk redocly.yaml .gitignore .editorconfig .gitattributes; do echo new >"$f"; done
mk .mvn 2
mk docs 9
mk load-tests 5
mk infra/terraform 33
mk deploy/aws 10
mk deploy/local 5
mk deploy/kind 8
mk deploy/grafana 6
mk api-gateway 53 pom
mk config-server 12 pom
mk discovery-service 12 pom
mk e2e-tests 11 pom
mk deploy/n8n 7
mk deploy/ad 10
mk yawar-platform 53 pom
mk deploy/helm 40
mk deploy/keycloak 8
mk ms-donors 115 pom
mk ms-appointments 168 pom
mk ms-cold-chain 150 pom
mk coldchain-simulator 7 pom
git rm -q infra/old.tf
git add -A && git commit -qm qa
git switch -q production
export FAKE_QA_RUN=4242

total=$(git diff --name-only qa production | wc -l)
eq "qa has 777 files that production lacks (the deleted one included)" 777 "$total"

staged() { git diff --cached --name-only | paste -sd, -; }
size() { git diff --cached --name-only | wc -l; }
CARRIED_FILES=$'.github/scripts/release-parts.sh\n.github/workflows/release-ci.yml'
own() { grep -vxF -e .github/scripts/release-parts.sh -e .github/workflows/release-ci.yml "$1" || true; } # without the carried files

# --- the plan: one part per group ---
count_out=$("$parts" count)
list_out=$("$parts" list)
BASE='CI, docs, local stack and infrastructure'
LAST='qa → production: ms-cold-chain, tag and Release'
eq "four groups make four parts and the merge from qa" 5 "$(wc -l <<<"$list_out")"
eq "the parts are numbered 1 to 5" "1,2,3,4,5" "$(cut -f1 <<<"$list_out" | paste -sd, -)"
eq "the contents of the parts, in order" "$BASE|platform services|ms-donors|ms-appointments|$LAST" "$(cut -f4 <<<"$list_out" | paste -sd'|' -)"
# The base part has the two files that test a part as its own; the other branches carry them on top of their group.
eq "the size of each part" "179,160,117,170,157" "$(cut -f2 <<<"$list_out" | paste -sd, -)"
eq "a part can be bigger than 50 files: a microservice is not split" "117,170" "$(awk -F'\t' '$1 < 5 && $4 ~ /^ms-/ {print $2}' <<<"$list_out" | paste -sd, -)"
eq "the table has a row per part" 5 "$(grep -cE '^[0-9]+ of 5 ' <<<"$count_out")"
eq "the table says that every part carries the files that test it" 1 "$(grep -c '^every part also carries: .github/workflows/release-ci.yml .github/scripts/release-parts.sh' <<<"$count_out")"
eq "Terraform and the platform deploy, the last part is the merge from qa" "1:terraform,2:platform,5:full" \
  "$(awk -F'\t' '$3 != "verify" {printf "%s%s:%s", s, $1, $3; s = ","}' <<<"$list_out")"
eq "the title of a part" "🚀 release(production): part 1 of 5 — $BASE" "$("$parts" title 1)"
eq "the title of a microservice" "🚀 release(production): part 4 of 5 — ms-appointments" "$("$parts" title 4)"
eq "the title of the last part" "🚀 release(production): part 5 of 5 — $LAST" "$("$parts" title 5)"
no "there is no title for a part that does not exist" "$parts" title 6

# Every part but the last is a branch: its files are staged (and nothing else), the parts never share a file of their own
# and together with the pull request from qa they are qa.
: >"$tmp/all"
for n in 1 2 3 4; do
  "$parts" create "$n" >/dev/null
  eq "part $n stages as many files as the plan says" "$(awk -F'\t' -v n="$n" '$1 == n {print $2}' <<<"$list_out")" "$(size)"
  git diff --cached --name-only >"$tmp/part-$n"
  eq "part $n carries the workflow and the script that test it" "$CARRIED_FILES" "$(grep -xF -e .github/scripts/release-parts.sh -e .github/workflows/release-ci.yml "$tmp/part-$n")"
  if [ "$n" = 1 ]; then cat "$tmp/part-$n" >>"$tmp/all"; else own "$tmp/part-$n" >>"$tmp/all"; fi
  git reset -q --hard
  git switch -q production
  git branch -q -D "release/production-$n"
done
git diff --name-only qa production | sort >"$tmp/diff"
sort "$tmp/all" >"$tmp/all-sorted"
eq "the parts have no file of their own in common" 0 "$(uniq -d "$tmp/all-sorted" | wc -l)"
comm -23 "$tmp/diff" "$tmp/all-sorted" >"$tmp/part-5"
eq "what no branch carries is what the pull request from qa brings: the cold chain and its simulator" "157 157" \
  "$(wc -l <"$tmp/part-5") $(grep -cE '^(ms-cold-chain|coldchain-simulator)/' "$tmp/part-5")"
eq "all the CI is in part 1" "$(grep -c '^\.github/' "$tmp/diff")" "$(grep -c '^\.github/' "$tmp/part-1")"
eq "Terraform is complete in the one part that deploys it" "34" "$(grep -c '^infra/' "$tmp/part-1")"

# A module or a folder is never split: it is in one part only.
in_parts() { # <folder> -> how many parts have a file of it
  local n out=0
  for n in 1 2 3 4 5; do if grep -q "^$1/" "$tmp/part-$n"; then out=$((out + 1)); fi; done
  echo "$out"
}
for module in api-gateway config-server discovery-service e2e-tests yawar-platform ms-donors ms-appointments ms-cold-chain \
  coldchain-simulator deploy/helm deploy/keycloak deploy/aws deploy/n8n deploy/ad deploy/local deploy/kind deploy/grafana \
  infra/terraform docs load-tests; do
  eq "$module is not split between parts" 1 "$(in_parts "$module")"
done

# --- what a part tests depends only on its files ---
plan() { printf '%s\n' "$@" | "$parts" test-plan; }
kinds() { plan "$@" | jq -r '[.[].kind] | join(",")'; }
eq "CI files: unit and functional shell tests" "unit,functional" "$(kinds .github/scripts/test-blood-key.sh .github/workflows/ci.yml)"
eq "CI files: the shell tests, no modules" "true:" "$(plan .github/ci.yml | jq -r '.[0] | "\(.scripts):\(.modules)"')"
eq "OpenAPI and AsyncAPI files: contracts" "contracts" "$(kinds docs/openapi/donors.yaml docs/asyncapi/events.yaml)"
eq "Documentation without contracts has no test" "none" "$(kinds docs/BRANCHING.md)"
eq "load-tests: load (k6) only" "load" "$(kinds load-tests/donors-me.js)"
eq "Terraform: terraform only, no e2e and no load" "terraform" "$(kinds infra/terraform/main.tf)"
eq "deploy/local and deploy/kind: their smoke tests, and e2e and load on that stack" "local,kind,e2e,load" "$(kinds deploy/local/compose.yaml deploy/kind/kind-up.sh)"
eq "api-gateway: unit, functional, e2e and load" "unit,functional,e2e,load" "$(kinds api-gateway/pom.xml)"
eq "api-gateway: only its own module" "api-gateway" "$(plan api-gateway/pom.xml | jq -r '.[0].modules')"
eq "config-server and discovery-service: unit, functional and e2e, no load" "unit,functional,e2e" "$(kinds config-server/pom.xml discovery-service/pom.xml)"
eq "config-server and discovery-service: their modules" "config-server,discovery-service" "$(plan config-server/pom.xml discovery-service/pom.xml | jq -r '.[0].modules')"
eq "e2e-tests: the e2e suite only" "e2e" "$(kinds e2e-tests/pom.xml)"
eq "yawar-platform is a library: unit and functional, no e2e and no load" "unit,functional" "$(kinds yawar-platform/pom.xml)"
eq "ms-donors: unit, functional, e2e and load" "unit,functional,e2e,load" "$(kinds ms-donors/pom.xml)"
eq "ms-appointments: unit, functional, e2e and load" "unit,functional,e2e,load" "$(kinds ms-appointments/pom.xml)"
eq "ms-appointments: the load job knows it carries the module (its short k6 scripts run)" "ms-appointments" \
  "$(plan ms-appointments/pom.xml | jq -r '.[] | select(.kind == "load") | .modules')"
eq "ms-cold-chain and its simulator: unit, functional and the cold chain job, on its own stack" "unit,functional,coldchain" \
  "$(kinds ms-cold-chain/pom.xml coldchain-simulator/pom.xml)"
eq "ms-cold-chain and its simulator: their modules" "ms-cold-chain,coldchain-simulator" \
  "$(plan ms-cold-chain/pom.xml coldchain-simulator/pom.xml | jq -r '.[0].modules')"
eq "the cold chain job is named cold chain" "cold chain" "$(plan ms-cold-chain/pom.xml | jq -r '.[] | select(.kind == "coldchain") | .name')"
eq "a part with the two files that test it also runs the shell tests" "unit,functional,e2e,load:true" \
  "$(kinds ms-donors/pom.xml .github/workflows/release-ci.yml .github/scripts/release-parts.sh):$(plan ms-donors/pom.xml .github/scripts/release-parts.sh | jq -r '.[0].scripts')"
eq "deploy/n8n: n8n" "n8n" "$(kinds deploy/n8n/check.mjs)"
eq "deploy/ad: ad" "ad" "$(kinds deploy/ad/test-binds.sh)"
eq "deploy/helm: helm" "helm" "$(kinds deploy/helm/yawar/Chart.yaml)"
# The node scripts (backup and restore among them) are checked against a real cert-manager and a real directory.
eq "deploy/aws: kind (TLS certificate of a backup) and ad (directory of a backup)" "kind,ad" "$(kinds deploy/aws/node-lib.sh)"
eq "deploy/keycloak: e2e and load with that realm, and its checks" "e2e,load,keycloak" "$(kinds deploy/keycloak/test_realm.py)"
eq "a module and the CI: its jobs with the modules and the shell tests" "unit,functional,e2e,load:ms-donors:true" \
  "$(kinds ms-donors/pom.xml .github/ci.yml):$(plan ms-donors/pom.xml .github/ci.yml | jq -r '.[0].modules'):$(plan ms-donors/pom.xml .github/ci.yml | jq -r '.[0].scripts')"
eq "a part with nothing that has tests gets the job that fails" "none" "$(kinds README.md)"
eq "the plan of no file at all is the job that fails" "none" "$("$parts" test-plan </dev/null | jq -r '.[0].kind')"
eq "every job of the plan has a name, modules and scripts" "ok" \
  "$(plan ms-donors/pom.xml .github/ci.yml docs/openapi/a.yaml | jq -r 'if all(.[]; has("kind") and has("name") and has("modules") and has("scripts")) then "ok" else "no" end')"
eq "the unit shell tests are the ones without real services" "check-executable-scripts lint-scripts test-blood-key test-stable-secrets test-environment-down test-deploy-data test-env-commands test-image-tags test-platform-release test-require-tests" \
  "$("$parts" scripts-tests unit | sed 's/::.*//' | paste -sd' ' -)"
eq "the functional shell tests use real services" "test-db-backup test-build-cache test-release-parts" \
  "$("$parts" scripts-tests functional | sed 's/::.*//' | paste -sd' ' -)"
for script in $("$parts" scripts-tests unit | sed 's/.*:://'); do
  eq "unit test script $script exists" "ok" "$([ -f "$scripts/../../$script" ] && echo ok || echo missing)"
done
eq "why the load tests do not apply to a library" "library, it serves no traffic" "$(printf '%s\n' yawar-platform/pom.xml | "$parts" not-applicable)"
eq "why e2e and load do not apply to the cold chain" "run by the cold chain job, on its own stack (see the other checks)" "$(printf '%s\n' ms-cold-chain/pom.xml | "$parts" not-applicable)"
eq "why they do not apply to infrastructure code" "infrastructure code, covered by terraform test" "$(printf '%s\n' infra/terraform/main.tf | "$parts" not-applicable)"
for n in 1 2 3 4 5; do
  eq "part $n has at least one job with tests" "ok" "$("$parts" test-plan <"$tmp/part-$n" | jq -r 'if (.[0].kind != "none") then "ok" else "none" end')"
  eq "part $n runs the tests of every module it carries" "ok" \
    "$(m=$(grep -oE '^(api-gateway|config-server|discovery-service|yawar-platform|ms-donors|ms-appointments|ms-cold-chain|coldchain-simulator)/' "$tmp/part-$n" | tr -d / | sort -u | paste -sd, -); \
       w=$("$parts" test-plan <"$tmp/part-$n" | jq -r '[.[] | select(.kind == "unit") | .modules] | first // ""' | tr , '\n' | sort | paste -sd, -); \
       [ "$m" = "$w" ] && echo ok || echo "$m != $w")"
done
# The four kinds of tests of the course (unit, functional, e2e, load) run in every part that is a branch. The last part is
# the pull request qa -> production, which ci.yml tests whole, with the same four.
for n in 1 2 3 4; do
  eq "part $n runs unit, functional, e2e and load tests" "unit,functional,e2e,load" \
    "$("$parts" test-plan <"$tmp/part-$n" | jq -r '[.[].kind | select(. == "unit" or . == "functional" or . == "e2e" or . == "load")] | join(",")')"
done

# --- make release-part ---
"$parts" create 1 >/dev/null
eq "part 1 starts from production" "$(git rev-parse production)" "$(git rev-parse HEAD)"
eq "part 1 brings the file of qa" "new" "$(cat .github/scripts/f1.txt)"
git commit -qm "$("$parts" title 1)"
ok "the guard passes with a part identical to qa" "$parts" verify HEAD
git switch -q production
no "creating a part twice is refused" "$parts" create 1
no "the last part is the merge from qa, not a branch" "$parts" create 5
no "part 0 is not a branch" "$parts" create 0
no "a part that does not exist is refused" "$parts" create 6

# --- the parts are merged in any order: the numbers do not move ---
"$parts" create 4 >/dev/null
eq "a microservice of 168 files is one part" 170 "$(size)"
git commit -qm "$("$parts" title 4)"
ok "the guard passes with a part of more than 50 files" "$parts" verify HEAD
git switch -q production
git merge -q --no-ff release/production-4 -m "Merge pull request #19 from yawar-uce/release/production-4"
eq "part 4 was merged first: the others keep their numbers" "1,2,3,5" "$("$parts" list | cut -f1 | paste -sd, -)"
eq "the plan keeps its five parts" "🚀 release(production): part 2 of 5 — platform services" "$("$parts" title 2)"
no "a part already in production is refused" "$parts" create 4
no "a part already in production has no title" "$parts" title 4
git merge -q --no-ff release/production-1 -m "Merge pull request #11 from yawar-uce/release/production-1"
eq "part 1 was merged after part 4" "2,3,5" "$("$parts" list | cut -f1 | paste -sd, -)"
eq "production has the files that test a part: the next parts do not carry them" "158,115,157" "$("$parts" list | cut -f2 | paste -sd, -)"
eq "the table no longer says that the parts carry them" 0 "$("$parts" count | grep -c '^every part also carries' || true)"
eq "the parts that are left add up to what production lacks" "$(git diff --name-only qa production | wc -l)" "$("$parts" list | awk -F'\t' '{s += $2} END {print s}')"

"$parts" create 2 >/dev/null
eq "part 2 has what the plan says after two parts are merged" 158 "$(size)"
git commit -qm "$("$parts" title 2)"
git switch -q production
git merge -q --ff-only release/production-2
eq "a part merged with rebase and merge is counted too" "3,5" "$("$parts" list | cut -f1 | paste -sd, -)"

"$parts" create 3 >/dev/null
git commit -qm "$("$parts" title 3)"
git switch -q production

# --- update: qa changes after the part was cut; the branch follows it with one more commit, no rewriting ---
git switch -q release/production-3
before=$(git rev-parse HEAD)
eq "an up-to-date part has nothing to update" 0 "$("$parts" update 3 >/dev/null; git diff --cached --name-only | wc -l)"
git switch -q qa
echo changed >ms-donors/f1.txt
echo brand-new >ms-donors/brand-new.txt
echo late-fix >.github/scripts/late-fix.sh
git add -A && git commit -qm "qa changes after the part was cut"
git switch -q release/production-3
"$parts" update 3 >/dev/null
git commit -qm "update"
ok "the updated part is identical to qa" "$parts" verify HEAD
eq "the update is one more commit on top of the old head" "$before" "$(git rev-parse HEAD~1)"
eq "the updated part is the part 3 of the new plan" "$("$parts" list | awk -F'\t' '$1 == 3 {print $2}')" "$(git diff --name-only production HEAD | wc -l)"
eq "the updated part has the new file of its group and not the one of another group" "1 0" \
  "$(git diff --name-only production HEAD | grep -c '^ms-donors/brand-new.txt$') $(git diff --name-only production HEAD | grep -c '^\.github/' || true)"
eq "a group that is in production again gets its number back when qa changes it" "1" "$("$parts" list | awk -F'\t' -v b="$BASE" '$4 == b {print $1}')"
no "update only works on the branch of the part" "$parts" update 2
git switch -q qa
git reset -q --hard HEAD~1
git switch -q production
git branch -q -D release/production-3

# --- the guard ---
git switch -q -c release/production-differs production
mkdir -p ms-donors; echo other >ms-donors/f1.txt
git add -A && git commit -qm "different from qa"
no "the guard fails when a file differs from qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-bad
echo extra >api-gateway/Extra.java
git add -A && git commit -qm "file that qa does not have"
no "the guard fails when a file is not in qa" "$parts" verify HEAD

git switch -q production
git switch -q -c release/production-big
git diff --name-only --diff-filter=A production qa -- ms-donors ms-cold-chain | xargs git checkout qa --
git commit -qm "the files of two modules"
ok "the guard has no limit of files for a part" "$parts" verify HEAD
FAKE_QA_RUN= no "the guard fails without a successful qa deployment" "$parts" verify HEAD
ok "the guard passes again with the deployment" "$parts" verify HEAD
git switch -q production

# The last part is a PR from qa: before the first release it may only carry the files of the last group.
no "qa into production is refused while other parts are not in production" "$parts" check-size qa
git switch -q -c after-the-parts production
git checkout -q qa -- ms-donors
git commit -qm "the last branch part is in production"
ok "qa into production passes when only the last group is left" env PRODUCTION_REF=after-the-parts "$parts" check-size qa
git switch -q production
git branch -q -D after-the-parts
git tag -a v0.0.1 -m test qa
ok "qa into production has no limit once there is a version" "$parts" check-size qa
git tag -d v0.0.1 >/dev/null

# --- the deletion that qa made goes up with its part ---
git switch -q -c release/production-keeps-deleted production
echo changed >infra/old.tf 2>/dev/null || { mkdir -p infra; echo changed >infra/old.tf; }
git add -A && git commit -qm "keeps a file that qa deleted, changed" --allow-empty
no "the guard fails when qa deleted the file and the part changes it" "$parts" verify HEAD
git switch -q production

# --- deployment mode and tag: files the part touches, from its pull request ---
sha=$(git rev-parse qa) # a commit whose files are the ones of qa: every group in it is complete
start=$(git rev-list --max-parents=0 production) # production before any part
mode() { FAKE_PR_REFS=$1 FAKE_PR_FILES=$2 "$parts" mode "${3:-$sha}"; }
eq "a part that completes Terraform applies it" "terraform 3 12" "$(mode 'release/production-3 12' $'infra/terraform/f1.txt\n.github/workflows/release-ci.yml')"
eq "the part of the chart deploys the platform when the code of the platform is in production" "platform 7 13" "$(mode 'release/production-7 13' $'deploy/helm/f1.txt\ndeploy/keycloak/f1.txt')"
eq "the platform includes Terraform: it applies it anyway" "platform 8 14" "$(mode 'release/production-8 14' $'infra/terraform/f1.txt\ndeploy/keycloak/f1.txt')"
eq "the part of a platform service deploys the platform when it is the one that completes it" "platform 4 15" "$(mode 'release/production-4 15' 'api-gateway/f1.txt')"
eq "the library of the platform services completes it too" "platform 6 15" "$(mode 'release/production-6 15' 'yawar-platform/f1.txt')"
eq "a microservice only verifies" "verify 8 15" "$(mode 'release/production-8 15' 'ms-donors/f1.txt')"
eq "ms-appointments and ms-cold-chain only verify" "verify 9 15,verify 10 15" \
  "$(mode 'release/production-9 15' 'ms-appointments/f1.txt'),$(mode 'release/production-10 15' $'ms-cold-chain/f1.txt\ncoldchain-simulator/f1.txt')"
eq "a CI part only verifies" "verify 1 16" "$(mode 'release/production-1 16' '.github/scripts/f1.txt')"
eq "a part that does not complete Terraform only verifies" "verify 2 17" \
  "$(mode 'release/production-2 17' 'infra/terraform/f1.txt' "$start")"
# The chart is merged before the services of the platform: nothing to deploy yet. The service that completes it deploys.
git switch -q -c chart-first "$start"
git checkout -q qa -- deploy/aws deploy/helm deploy/keycloak
git commit -qm "the chart, before the platform services"
eq "the chart merged before the platform code only verifies" "verify 7 18" "$(mode 'release/production-7 18' 'deploy/helm/f1.txt' "$(git rev-parse HEAD)")"
git checkout -q qa -- api-gateway config-server discovery-service
git commit -qm "the services, without the library"
eq "the platform is not deployed while the library is missing" "verify 5 19" "$(mode 'release/production-5 19' 'config-server/f1.txt' "$(git rev-parse HEAD)")"
git checkout -q qa -- yawar-platform
git commit -qm "the library: the platform is complete"
eq "the part that completes the platform deploys it, whichever it is" "platform 6 20" "$(mode 'release/production-6 20' 'yawar-platform/f1.txt' "$(git rev-parse HEAD)")"
eq "a later part that brings nothing of the platform only verifies" "verify 8 21" "$(mode 'release/production-8 21' 'ms-donors/f1.txt' "$(git rev-parse HEAD)")"
git switch -q production
git branch -q -D chart-first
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
eq "Terraform is verified with its whole group" "infra/" "$("$parts" verify-paths terraform | paste -sd, -)"
eq "the platform is verified with the code of its services and the chart" \
  "api-gateway,config-server,discovery-service,yawar-platform,deploy/aws/,deploy/helm/,deploy/keycloak/" "$("$parts" verify-paths platform | paste -sd, -)"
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

# The workflows honour it.
workflows=$scripts/../workflows
count() { grep -cF -- "$1" || true; } # lines that contain the text, 0 when none
ci_yml=$workflows/ci.yml
rel=$workflows/release-ci.yml
eq "ci.yml does not test the pull requests to production" "1" "$(count 'branches: [dev, qa]' <"$ci_yml")"
eq "release-ci.yml: the kind job restores the TLS certificate of a backup" "1" "$(count '::make kind-tls-test' <"$rel")"
eq "release-ci.yml: the ad job puts the directory of a backup back" "1" "$(count '::make ad-backup-test' <"$rel")"
eq "ci.yml has no leftover of the tests of a part" 0 "$(grep -cE 'test_part|part_jobs|part_modules|qa_sha|test-jobs|part-gate' "$ci_yml" || true)"
eq "release-ci.yml tests the pull requests to production" "1" "$(count 'branches: [production]' <"$rel")"
eq "release-ci.yml: the jobs come from the plan of the files of the pull request" "1 1" \
  "$(count 'files=$($parts pr-files "$PR")' <"$rel") $(count 'plan=$($parts test-plan <<<"$files")' <"$rel")"
eq "release-ci.yml: the matrix is the plan, so a job that does not apply is not created" 1 \
  "$(count 'include: ${{ fromJSON(needs.scope.outputs.plan) }}' <"$rel")"
eq "release-ci.yml: the job is named as its kind" 1 "$(grep -cxF '    name: ${{ matrix.name }}' "$rel" || true)"
eq "release-ci.yml: the tests run on the qa commit" 1 "$(count 'ref: ${{ needs.scope.outputs.qa_sha }}' <"$rel")"
eq "release-ci.yml: a part without tests fails" 1 "$(count "if: \${{ matrix.kind == 'none' }}" <"$rel")"
eq "release-ci.yml: a job that ran no test fails" 1 "$(count "require-tests.sh \"\${{ matrix.name }}\" 'reports/*.xml'" <"$rel")"
eq "release-ci.yml: every job publishes its results" 1 "$(count 'name: ${{ matrix.name }} results' <"$rel")"
eq "release-ci.yml: only the tests of the modules of the part (-pl), without the tests of what they need" "2 1" \
  "$(count 'verify -pl "$MODULES"' <"$rel") $(count 'install -pl "$MODULES" -am -DskipTests' <"$rel")"
eq "release-ci.yml: the load test is the gate profile" 1 "$(count 'make load PROFILE=gate' <"$rel")"
eq "release-ci.yml: the e2e and load stack has ms-appointments" 1 \
  "$(count 'postgres rabbitmq redis keycloak config-server discovery-service ms-donors ms-appointments api-gateway' <"$rel")"
eq "release-ci.yml: a part with ms-appointments runs its short k6 scripts" 1 \
  "$(count "if: \${{ matrix.kind == 'load' && contains(matrix.modules, 'ms-appointments') }}" <"$rel")"
eq "release-ci.yml: the cold chain has its e2e classes and its short k6 scripts, on its own stack" "1 1 1" \
  "$(count "make e2e E2E_TESTS='ColdChain*E2E'" <"$rel") $(count 'for target in load-coldchain-ingest load-coldchain load-coldchain-spike load-coldchain-stress; do' <"$rel") $(count 'timescaledb kafka mosquitto ms-cold-chain' <"$rel")"
eq "release-ci.yml: the compose file is the one of the repository" "1 ok" \
  "$(count '-f deploy/local/compose.yaml' <"$rel" | awk '{print ($1 >= 1) ? 1 : 0}') $([ -f "$scripts/../../deploy/local/compose.yaml" ] && echo ok || echo missing)"
eq "release-ci.yml: the gate is the required check ci" "1 1" "$(count '  ci:' <"$rel") $(count 'needs: [scope, tests]' <"$rel")"
eq "deploy.yml: the files of the part and the mode choose what qa run verifies them" "1 1" \
  "$(count 'release-parts.sh verify-paths verify "$PR"' <"$workflows/deploy.yml") $(count 'release-parts.sh verify-paths "$MODE" "$PR"' <"$workflows/deploy.yml")"
eq "branch-guard.yml: any part number, and a check of the pull request from qa" "1 1" \
  "$(count '^release/production-[1-9][0-9]*$' <"$workflows/branch-guard.yml") $(count 'release-parts.sh" check-size HEAD' <"$workflows/branch-guard.yml")"

# --- notes of the first release ---
notes=$("$scripts/release-notes.sh" production v1.0.0)
eq "the notes name the parts of the promotion" "### Promotion to production in 5 parts" "$(grep '^### Promotion' <<<"$notes")"
eq "the notes list the merged parts and the last one" "4" "$(grep -c '^- Part [0-9]* of 5' <<<"$notes")"
eq "the notes link the PR of a merged part" "- Part 1 of 5: $BASE, [#11](https://github.com/$GITHUB_REPOSITORY/pull/11)" "$(grep '^- Part 1 of' <<<"$notes")"
eq "the notes list a part that was merged out of order" "- Part 4 of 5: ms-appointments, [#19](https://github.com/$GITHUB_REPOSITORY/pull/19)" "$(grep '^- Part 4 of' <<<"$notes")"
eq "the notes end with the part of the tag" "- Part 5 of 5: qa → production, with the tag and the Release" "$(grep '^- Part 5 of' <<<"$notes")"

# --- the pull requests to dev that a part brings, and the parts that were cut by size before this plan ---
git init -q -b main "$tmp/history"
cd "$tmp/history"
echo base >README.md
git add -A && git commit -qm base
git branch dev
git branch qa
git branch production
pr() { # <number> <branch> <title> <file=content>...: a pull request merged into dev, as GitHub merges it
  local number=$1 branch=$2 title=$3 pair
  shift 3
  git switch -q -c "$branch" dev
  for pair in "$@"; do mkdir -p "$(dirname "${pair%%=*}")"; echo "${pair#*=}" >"${pair%%=*}"; done
  git add -A && git commit -qm "work of #$number"
  git switch -q dev
  git merge -q --no-ff "$branch" -m "Merge pull request #$number from yawar-uce/$branch" -m "$title"
}
promote() { git switch -q qa; git merge -q --no-ff dev -m "Merge pull request #$1 from yawar-uce/dev" -m "🚀 release(qa): promote dev to qa"; }
pr 1 feature/YAW-1-ci '👷 ci(ci): first workflow (YAW-1)' .github/workflows/ci.yml=v1
pr 2 feature/YAW-2-donors '✨ feat(ms-donors): donor profile (YAW-2)' ms-donors/pom.xml=v1 ms-donors/Donor.java=v1
pr 3 feature/YAW-3-infra '🧱 build(terraform): network (YAW-3)' infra/terraform/main.tf=v1
promote 4
# The three parts that were cut by size: CI, then Terraform; the third one is merged with a merge commit.
git switch -q production
git checkout -q qa -- .github && git commit -qm "🚀 release(production): part 1 of 5 — CI"
git checkout -q qa -- README.md 2>/dev/null; git commit -q --allow-empty -m "🚀 release(production): part 2 of 5 — CI + root Maven"
git switch -q -c release/production-3
git checkout -q qa -- infra && git commit -qm "🚀 release(production): part 3 of 5 — Terraform"
git switch -q production
git merge -q --no-ff release/production-3 -m "Merge pull request #5 from yawar-uce/release/production-3"
# After them: a fix of the CI, a new microservice, a fix of ms-donors and one more feature of it.
pr 6 fix/YAW-6-ci '🐛 fix(ci): retry the image pull (YAW-6)' .github/workflows/ci.yml=v2
pr 7 feature/YAW-7-appointments '✨ feat(ms-appointments): booking (YAW-7)' ms-appointments/pom.xml=v1 ms-appointments/Slot.java=v1
pr 8 fix/YAW-8-donors '🐛 fix(ms-donors): keep the consent date (YAW-8)' ms-donors/Donor.java=v2
pr 9 docs/YAW-9-donors '📝 docs(ms-donors): README of the service (YAW-9)' ms-donors/README.md=v1
promote 10
git switch -q production
export SIZE_PARTS=3
list_out=$("$parts" list)
eq "after three parts cut by size the plan goes on with one part per group" "4:$BASE,5:ms-donors,6:ms-appointments,7:$LAST" \
  "$(awk -F'\t' '{printf "%s%s:%s", s, $1, $4; s = ","}' <<<"$list_out")"
eq "the table says which parts were cut by size" 1 "$("$parts" count | grep -c '^Parts 1 to 3 were cut by size and are in production.$')"
eq "Terraform is in production: it is not a part" 0 "$(grep -c Terraform <<<"$list_out" || true)"
prs=$("$parts" original-prs 5)
eq "ms-donors brings its three pull requests, by type" "**✨ Features**|- #2 ✨ feat(ms-donors): donor profile (YAW-2)|**🐛 Fixes**|- #8 🐛 fix(ms-donors): keep the consent date (YAW-8)|**📝 Docs**|- #9 📝 docs(ms-donors): README of the service (YAW-9)" \
  "$(grep . <<<"$prs" | paste -sd'|' -)"
eq "the CI part brings only what production does not have: the fix, not the first workflow" "**🐛 Fixes**|- #6 🐛 fix(ci): retry the image pull (YAW-6)" \
  "$("$parts" original-prs 4 | grep . | paste -sd'|' -)"
eq "ms-appointments brings its pull request" "**✨ Features**|- #7 ✨ feat(ms-appointments): booking (YAW-7)" "$("$parts" original-prs 6 | grep . | paste -sd'|' -)"
eq "the last part has its list too: here no pull request changed the last group" "No pull request to dev changed these files." \
  "$("$parts" original-prs 7 2>&1)"
# A part of the new plan merged first (ms-appointments): CI and ms-donors keep their numbers.
git switch -q -c release/production-6 production
git checkout -q qa -- ms-appointments && git commit -qm "$("$parts" title 6)"
git switch -q production
git merge -q --no-ff release/production-6 -m "Merge pull request #11 from yawar-uce/release/production-6"
eq "with a part of the plan merged the numbers still start after the parts cut by size" "4:$BASE,5:ms-donors,7:$LAST" \
  "$("$parts" list | awk -F'\t' '{printf "%s%s:%s", s, $1, $4; s = ","}')"
export SIZE_PARTS=0
cd "$tmp/repo"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "All release part checks passed."
