#!/usr/bin/env bash
# First promotion to production in parts (YAW-29, docs/BRANCHING.md). The files that differ between origin/production and
# origin/qa are grouped (the groups below) and every group that production lacks something of is ONE part, however many
# files it has: a microservice is never split between two pull requests. The last group is not a branch: it is the normal
# PR qa -> production, which carries it (and anything no other group takes), runs the full deployment and gets the tag.
# Every other part is a PR from release/production-<n> whose files are identical to origin/qa. Those share no file of
# their own, so they can all be open at the same time and be merged in any order; the PR from qa comes after them.
#
# A group keeps its number while the others are merged: the numbers are not counted on what production still lacks but on
# a fixed commit, the one of production that merged the last of the SIZE_PARTS parts that were cut by size (40 to 50 files)
# before this plan; without such a commit, on the merge base of production and qa.
#
# A part is tested with the workflow and the script of its own merge commit (release-ci.yml, release-parts.sh). While
# production has older ones than qa, every part carries those two files too (CARRIED): they are identical in every part,
# so they do not conflict, and each pull request is tested by the plan it belongs to whatever the order of the merges.
#
# What each part tests depends only on its files (test-plan): see release-ci.yml and docs/BRANCHING.md.
#
# Usage: release-parts.sh list                   <part> <files> <deploy> <contents>, one line per part still to send
#        release-parts.sh files <n>              the files of part n, one per line
#        release-parts.sh count                  the same as a table (make release-parts)
#        release-parts.sh create <n>             local branch release/production-<n>, no commit, no push
#        release-parts.sh update <n>             on release/production-<n>: stage what makes it part <n> of the current plan
#                                                (qa changed after the part was cut), without rewriting history
#        release-parts.sh title <n>              "🚀 release(production): part <n> of <N> — <contents>"
#        release-parts.sh original-prs <n>       the pull requests to dev that part n brings, with their titles, by type
#        release-parts.sh verify [head]          branch-guard: every file that differs from production is the one of qa,
#                                                and qa has a successful deployment
#        release-parts.sh check-size [head]      branch-guard of qa -> production before the first release: only the files
#                                                of the last group (the parts go first)
#        release-parts.sh mode <sha>             "<full|verify|terraform|platform> <part|-> <pr|->" of a commit pushed to production
#        release-parts.sh release-version <sha>  the version to tag: empty for the parts, next-version.sh for the last one
#        release-parts.sh ci-scope <event> <base> <head> <head repo> <ref name> <sha>
#                                                "true" when ci builds and tests nothing (a part, or its merge into production)
#        release-parts.sh ci-part <event> <base> <head> <head repo>
#                                                n when ci tests part n on qa, otherwise nothing
#        release-parts.sh pr-files <pr>          the files of a pull request
#        release-parts.sh test-plan              (files on stdin) the jobs that test them, as the JSON matrix of release-ci.yml
#        release-parts.sh scripts-tests <unit|functional>   the shell tests of .github/scripts of that kind, "<name>::<command>"
#        release-parts.sh not-applicable         (files on stdin) why unit, functional, e2e or load do not apply to them
#        release-parts.sh evidence <pr> [sha]    the "Test evidence" table of a part, from the results checks of the commit
#        release-parts.sh verify-paths <mode> <pr>   pathspecs a qa run must have unchanged to verify what a deployment does
#        release-parts.sh platform-helm-args     Helm arguments of the platform deployment (ms-donors and the web at 0 replicas)
#        release-parts.sh qa-sha                 the commit of origin/qa the parts are cut from (needs a successful deployment)
# Env: GH_TOKEN, GITHUB_REPOSITORY (verify, mode, pr-files). Tests: GH (command of gh), QA_REF, PRODUCTION_REF, NO_FETCH,
#      SIZE_PARTS.
set -euo pipefail

QA=${QA_REF:-origin/qa}
PRODUCTION=${PRODUCTION_REF:-origin/production}
SIZE_PARTS=${SIZE_PARTS:-3}
CARRIED='.github/workflows/release-ci.yml .github/scripts/release-parts.sh'
read -ra gh <<<"${GH:-gh}"
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

die() { echo "::error::$*" >&2; exit 1; }

# The parts, in order: index, key, what production deploys when the part is complete, name, path prefixes ('.' = the files
# of the repository root, '*' = whatever is left). The last row is the pull request qa -> production.
TERRAFORM_PATHS='infra/'
CHART_PATHS='deploy/aws/ deploy/helm/ deploy/keycloak/'
groups() {
  printf '%s\t%s\t%s\t%s\t%s\n' \
    1 base terraform 'CI, docs, local stack and infrastructure' ".github/ . .mvn/ docs/ load-tests/ deploy/local/ deploy/kind/ deploy/grafana/ $TERRAFORM_PATHS $CHART_PATHS" \
    2 platform platform 'platform services' 'yawar-platform/ api-gateway/ config-server/ discovery-service/ e2e-tests/ deploy/n8n/ deploy/ad/' \
    3 donors none 'ms-donors' 'ms-donors/' \
    4 appointments none 'ms-appointments' 'ms-appointments/' \
    5 coldchain none 'ms-cold-chain' 'ms-cold-chain/ coldchain-simulator/ *'
}
FINAL_GROUP=5

# The code that the platform deployment runs: its images come from a qa run whose code is the one now in production.
platform_code() { printf '%s\n' api-gateway config-server discovery-service yawar-platform; }

changed() { git -c core.quotepath=off diff --name-only --no-renames "$PRODUCTION" "$QA" "$@"; }

# "<group index>\t<path>\t<index of its prefix in the group>" for the paths on stdin.
classify() {
  G=$(groups) awk '
    BEGIN {
      n = split(ENVIRON["G"], row, "\n")
      for (i = 1; i <= n; i++) {
        split(row[i], f, "\t")
        idx[i] = f[1]
        np[i] = split(f[5], pre, " ")
        for (j = 1; j <= np[i]; j++) prefix[i, j] = pre[j]
      }
    }
    NF {
      for (i = 1; i <= n; i++)
        for (j = 1; j <= np[i]; j++) {
          p = prefix[i, j]
          if ((p == "." && index($0, "/") == 0) || p == "*" || (p != "." && substr($0, 1, length(p)) == p)) {
            print idx[i] "\t" $0 "\t" j
            next
          }
        }
    }'
}

# "<commit> <n>": the commit of production the numbers are counted on, and the parts that were in production then. It is the
# newest commit of production that merged one of the first SIZE_PARTS parts ("🚀 release(production): part <n> of <N> — ..."
# or the merge of release/production-<n>); without one, the merge base of production and qa and no part.
plan_base() {
  local found
  found=$(git log --first-parent --format='%H%x09%s' "$PRODUCTION" 2>/dev/null | awk -F'\t' -v max="$SIZE_PARTS" '
    {
      n = 0; s = $2
      if (s ~ /^🚀 release\(production\): part [0-9]+ of [0-9]+ /) { sub(/^[^0-9]*part /, "", s); n = s + 0 }
      else if (s ~ /^Merge pull request #[0-9]+ from [^\/]*\/release\/production-[0-9]+$/) { sub(/.*\/release\/production-/, "", s); n = s + 0 }
      if (n >= 1 && n <= max) { if (sha == "") sha = $1; if (n > top) top = n }
    }
    END { if (sha != "") print sha, top }')
  if [ -n "$found" ]; then echo "$found"; else echo "$(git merge-base "$PRODUCTION" "$QA") 0"; fi
}

# The files that test a part and that production does not have yet as qa has them: every part carries them.
carried() {
  local f
  for f in $CARRIED; do
    git diff --quiet "$PRODUCTION" "$QA" -- "$f" || echo "$f"
  done
}

# PLAN: "<part>\t<group>\t<path>" for every file production lacks, M parts that were cut before this plan, N the last part
# (the merge from qa, which carries FINAL_GROUP), TOTAL files. A group is one part. Its number is M plus its place among
# the groups of the plan: the ones that qa changed since the commit of plan_base, so it does not move when another part is
# merged first.
PLAN=
M=0
N=0
TOTAL=0
load_plan() {
  [ -z "${PLAN_LOADED:-}" ] || return 0
  PLAN_LOADED=1
  local base stream planned
  read -r base M < <(plan_base)
  stream=$(changed | classify | LC_ALL=C sort -t$'\t' -k1,1n -k3,3n -k2,2)
  TOTAL=$(grep -c . <<<"$stream" || true)
  planned=$({
    git -c core.quotepath=off diff --name-only --no-renames "$base" "$QA" | classify
    printf '%s\n' "$stream"
  } | awk -F'\t' -v last="$FINAL_GROUP" 'NF && $1 != last {print $1}' | sort -n -u)
  N=$((M + $(grep -c . <<<"$planned" || true) + 1))
  PLAN=$(P=$planned awk -F'\t' -v m="$M" -v last="$FINAL_GROUP" -v n="$N" '
    BEGIN { c = split(ENVIRON["P"], g, "\n"); for (i = 1; i <= c; i++) number[g[i]] = m + i; number[last] = n }
    NF { print number[$1] "\t" $1 "\t" $2 }' <<<"$stream")
}

# The files of the group of part n (its own files).
own_files() { awk -F'\t' -v n="$1" '$1 == n {print $3}' <<<"$PLAN"; }

# The files of the pull request of part n: its own and, while production lacks them, the ones that test a part.
part_files() {
  local own
  own=$(own_files "$1")
  [ -n "$own" ] || return 0
  { printf '%s\n' "$own"; carried; } | awk 'NF && !seen[$0]++'
}

part_topic() { # names of the groups of the part, in order
  local n=$1 idx key deploy name prefixes out="" sep=""
  while IFS=$'\t' read -r idx key deploy name prefixes; do
    if awk -F'\t' -v n="$n" -v g="$idx" '$1 == n && $2 == g {found = 1} END {exit !found}' <<<"$PLAN"; then
      out+="$sep$name"
      sep=" + "
    fi
  done < <(groups)
  echo "$out"
}

# verify | terraform | platform | full, as planned: the part of the Terraform group applies Terraform and the one of the
# chart deploys the platform (when what they need is in production too: `mode` decides on the merged commit). The last part
# is the merge from qa: the normal flow, with the tag.
part_deploy() {
  local n=$1 idx key deploy name prefixes kind=verify
  if [ "$n" -ge "$N" ]; then echo full; return; fi
  while IFS=$'\t' read -r idx key deploy name prefixes; do
    [ "$deploy" != none ] || continue
    if awk -F'\t' -v n="$n" -v g="$idx" '$1 == n && $2 == g {found = 1} END {exit !found}' <<<"$PLAN"; then kind=$deploy; fi
  done < <(groups)
  echo "$kind"
}

# The numbers of the parts that production still lacks (the last one included).
pending() { { awk -F'\t' 'NF {print $1}' <<<"$PLAN"; echo "$N"; } | sort -n -u; }

final_topic() { # "qa → production: <name of the last group>, tag and Release"
  echo "qa → production: $(groups | awk -F'\t' -v g="$FINAL_GROUP" '$1 == g {print $4}'), tag and Release"
}

list() {
  load_plan
  local n
  while read -r n; do
    if [ "$n" -ge "$N" ]; then
      printf '%s\t%s\t%s\t%s\n' "$n" "$(own_files "$N" | grep -c . || true)" full "$(final_topic)"
    else
      printf '%s\t%s\t%s\t%s\n' "$n" "$(part_files "$n" | grep -c . || true)" "$(part_deploy "$n")" "$(part_topic "$n")"
    fi
  done < <(pending)
}

count() {
  load_plan
  local n files deploy topic
  [ "$M" -eq 0 ] || echo "Parts 1 to $M were cut by size and are in production."
  printf '%-9s %6s  %-10s %s\n' part files deploys contents
  while IFS=$'\t' read -r n files deploy topic; do
    [ "$deploy" != verify ] || deploy=verifies
    [ "$deploy" != full ] || deploy="full + tag"
    printf '%-9s %6s  %-10s %s\n' "$n of $N" "$files" "$deploy" "$topic"
  done < <(list)
  echo "total: $TOTAL files differ between $PRODUCTION and $QA, one part per microservice or function"
  [ -z "$(carried)" ] || echo "every part also carries: $(carried | paste -sd' ' -) (production has older ones)"
}

is_part() { [[ ${1:-} =~ ^[1-9][0-9]*$ ]] && [ "$1" -lt "$N" ] && [ -n "$(own_files "$1")" ]; }

title() {
  load_plan
  if [ "${1:-}" = "$N" ]; then echo "🚀 release(production): part $N of $N — $(final_topic)"; return; fi
  is_part "${1:-}" || die "part ${1:-} is not one of the parts left: $(pending | paste -sd' ' -)"
  echo "🚀 release(production): part $1 of $N — $(part_topic "$1")"
}

create() {
  load_plan
  [[ ${1:-} =~ ^[1-9][0-9]*$ ]] || die "the part must be a number: make release-parts lists them"
  [ "$1" -le "$N" ] || die "there is no part $1: the last one is $N"
  [ "$1" -lt "$N" ] || die "part $N is the last one: it is the PR qa -> production, not a branch"
  is_part "$1" || die "part $1 is already in production (parts left: $(pending | paste -sd' ' -))"
  local branch=release/production-$1 f files
  git diff --quiet && git diff --cached --quiet || die "the working tree has changes: commit or stash them first"
  [ -n "${NO_FETCH:-}" ] || git fetch -q origin qa production
  git show-ref --verify --quiet "refs/heads/$branch" && die "$branch already exists"
  git switch -q --no-track -c "$branch" "$PRODUCTION"
  # What qa has is checked out from qa; what qa removed must go too, or the part would not be identical to qa.
  while IFS= read -r f; do
    if git cat-file -e "$QA:$f" 2>/dev/null; then GIT_LITERAL_PATHSPECS=1 git checkout "$QA" -- "$f"; else GIT_LITERAL_PATHSPECS=1 git rm -q -- "$f"; fi
  done < <(part_files "$1")
  files=$(git diff --cached --name-only | grep -c . || true)
  echo "$branch: part $1 of $N, $files files from $QA, staged on top of $PRODUCTION."
  echo "Contents: $(part_topic "$1"). Deploys: $(part_deploy "$1")."
  echo "Next: review, git commit -S -m '$(title "$1")', git push -u origin $branch, open the PR to production."
}

# Makes release/production-<n> the part n of the plan again after qa changed (a fix), with a new commit: what the branch
# has and the part does not goes back to production's version, what the part has is taken from qa. History is not rewritten.
update() {
  load_plan
  [[ ${1:-} =~ ^[1-9][0-9]*$ ]] || die "usage: $0 update <n>"
  [ "$(git branch --show-current)" = "release/production-$1" ] || die "switch to release/production-$1 first"
  is_part "$1" || die "part $1 is not a branch of the plan (parts left: $(pending | paste -sd' ' -))"
  git diff --quiet && git diff --cached --quiet || die "the working tree has changes: commit or stash them first"
  [ -n "${NO_FETCH:-}" ] || git fetch -q origin qa production
  local want have f
  want=$(part_files "$1")
  have=$(git -c core.quotepath=off diff --name-only --no-renames "$PRODUCTION" HEAD)
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    grep -qxF -- "$f" <<<"$want" && continue
    if git cat-file -e "$PRODUCTION:$f" 2>/dev/null; then GIT_LITERAL_PATHSPECS=1 git checkout "$PRODUCTION" -- "$f"; else GIT_LITERAL_PATHSPECS=1 git rm -q -- "$f"; fi
  done <<<"$have"
  while IFS= read -r f; do
    [ -n "$f" ] || continue
    if git cat-file -e "$QA:$f" 2>/dev/null; then GIT_LITERAL_PATHSPECS=1 git checkout "$QA" -- "$f"; else GIT_LITERAL_PATHSPECS=1 git rm -q --ignore-unmatch -- "$f"; fi
  done <<<"$want"
  echo "release/production-$1: $(git diff --cached --name-only | grep -c . || true) files changed to match part $1 of $N from $QA."
  echo "Next: review, git commit -S, git push origin release/production-$1 (no force: it is one more commit)."
}

# The pull requests to dev that part n brings to production, by type of change, as Markdown for the description of its pull
# request. A pull request is in the list when one of its commits changed a file of the part after the version that
# production has (every commit that touched it when production does not have the file). Titles come from the merge
# commits ("Merge pull request #<n> from <owner>/<branch>", with the title in the body); promotions and parts are left out.
original_prs() {
  load_plan
  [ "${1:-}" = "$N" ] || is_part "${1:-}" || die "part ${1:-} is not one of the parts left: $(pending | paste -sd' ' -)"
  local files merges f blob c commits="" m number title type
  files=$(own_files "$1")
  [ -n "$files" ] || { echo "No pull request to dev changed these files."; return; }
  # Commits that changed a file of the part since the version of production.
  while IFS= read -r f; do
    blob=$(git rev-parse -q --verify "$PRODUCTION:$f" 2>/dev/null || true)
    while IFS= read -r c; do
      if [ -n "$blob" ] && [ "$(git rev-parse -q --verify "$c:$f" 2>/dev/null || true)" = "$blob" ]; then break; fi
      commits+="$c"$'\n'
    done < <(GIT_LITERAL_PATHSPECS=1 git rev-list "$QA" -- "$f")
  done <<<"$files"
  commits=$(sort -u <<<"$commits")
  # Every merged pull request to dev, oldest first: a commit belongs to the first one that brought it.
  merges=$(git log --merges --reverse --format='%H%x09%s' "$QA" |
    sed -n 's|^\([0-9a-f]*\)\tMerge pull request #\([0-9][0-9]*\) from [^/]*/\(.*\)$|\1\t\2\t\3|p' |
    awk -F'\t' '$3 != "dev" && $3 != "qa" && $3 !~ /^release\/production-/')
  local seen="" rows=""
  while IFS=$'\t' read -r m number _; do
    [ -n "$m" ] || continue
    c=$(git rev-list "$m^1..$m^2" 2>/dev/null | sort | comm -12 - <(printf '%s\n' "$commits") | comm -23 - <(sort <<<"$seen"))
    [ -n "$c" ] || continue
    seen+="$c"$'\n'
    title=$(git log -1 --format=%b "$m" | sed -n '/./{p;q;}')
    type=$(sed -n 's/^[^a-z]*\([a-z][a-z]*\)[(:!].*/\1/p' <<<"$title")
    rows+="${type:-other}"$'\t'"$number"$'\t'"${title:-(no title)}"$'\n'
  done <<<"$merges"
  [ -n "$rows" ] || { echo "No pull request to dev changed these files."; return; }
  local kind label
  for kind in feat fix perf refactor test docs build ci chore revert other; do
    grep -q "^$kind"$'\t' <<<"$rows" || continue
    case $kind in
      feat) label='✨ Features' ;; fix) label='🐛 Fixes' ;; perf) label='⚡️ Performance' ;; refactor) label='♻️ Refactors' ;;
      test) label='✅ Tests' ;; docs) label='📝 Docs' ;; build) label='🧱 Build and infrastructure' ;; ci) label='👷 CI' ;;
      chore) label='🔧 Chores' ;; revert) label='⏪ Reverts' ;; *) label='Other' ;;
    esac
    echo "**$label**"
    awk -F'\t' -v k="$kind" '$1 == k {print "- #" $2 " " $3}' <<<"$rows"
    echo
  done
  # Types outside the list above.
  awk -F'\t' 'NF && $1 !~ /^(feat|fix|perf|refactor|test|docs|build|ci|chore|revert|other)$/ {print "- #" $2 " " $3}' <<<"$rows"
}

verify() {
  local head=${1:-HEAD} files different run
  mapfile -d '' -t files < <(GIT_LITERAL_PATHSPECS=1 git diff --name-only --no-renames -z "$PRODUCTION" "$head")
  if [ ${#files[@]} -gt 0 ]; then
    mapfile -d '' -t different < <(GIT_LITERAL_PATHSPECS=1 git diff --name-only --no-renames -z "$QA" "$head" -- "${files[@]}")
    if [ ${#different[@]} -gt 0 ]; then
      echo "::error::${#different[@]} of ${#files[@]} files differ from $QA: a release part only carries what qa already has." >&2
      printf '  %s\n' "${different[@]:0:30}" >&2
      exit 1
    fi
  fi
  echo "${#files[@]} files differ from $PRODUCTION and all are identical to $QA."
  run=$(qa_deployment)
  echo "qa deployment $run succeeded for $(git rev-parse --short "$QA")."
}

# The last part (qa -> production) is a normal PR, but before the first release it comes after the parts: it may only carry
# the files of the last group (and what no other group takes).
check_size() {
  local head=${1:-HEAD} others
  if git tag --list 'v[0-9]*' | grep -q .; then
    echo "There is already a version tag: not the first promotion, no limit."
    return 0
  fi
  others=$(git -c core.quotepath=off diff --name-only --no-renames "$PRODUCTION" "$head" | classify |
    awk -F'\t' -v g="$FINAL_GROUP" 'NF && $1 != g {print $2}')
  [ -z "$others" ] || die "$(grep -c . <<<"$others") files of other parts are not in production yet: merge the parts first (make release-parts)."
  echo "Only files of the last part: ready for the first release."
}

# The id of the successful qa deployment of the commit of qa; stops when there is none.
qa_deployment() {
  local run
  run=$("${gh[@]}" run list --workflow deploy.yml --branch qa --commit "$(git rev-parse "$QA^{commit}")" --status success \
    --limit 1 --json databaseId --jq '.[0].databaseId // empty')
  [ -n "$run" ] || die "$QA ($(git rev-parse --short "$QA")) has no successful qa deployment yet: wait for it or fix qa first."
  echo "$run"
}

# The qa commit that the parts are cut from and that ci tests in a part (the one branch-guard verifies).
qa_sha() {
  [ -n "${NO_FETCH:-}" ] || git fetch -q --no-tags origin qa
  qa_deployment >/dev/null
  git rev-parse "$QA^{commit}"
}

PART_RE='^release/production-([1-9][0-9]*)$'

# n when ci tests part n: a PR from release/production-<n> of this repository into production.
ci_part() { # <event> <base> <head> <head repository>
  local event=${1:-} base=${2:-} head=${3:-} head_repo=${4:-}
  if [[ $event == pull_request && $base == production && $head =~ $PART_RE && $head_repo == "${GITHUB_REPOSITORY:?}" ]]; then
    echo "${BASH_REMATCH[1]}"
  fi
}

pr_files() { "${gh[@]}" api "repos/${GITHUB_REPOSITORY:?}/pulls/${1:?usage: $0 pr-files <pr>}/files" --paginate --jq '.[].filename'; }

# What a part tests: only the tests of the code it carries, on the verified qa commit (release-ci.yml). Reads the files of the
# part on stdin and prints the jobs as a JSON array for the matrix of that workflow, one object per job that applies, in the
# order unit, functional, contracts, terraform, local stack, kind, e2e, load (k6), cold chain, n8n, ad, helm, keycloak:
#   .github/                       unit (test-*.sh) and functional (the ones with real services: PostgreSQL, build cache, parts)
#   <module>/ (a Java module)      unit, functional (IT, acceptance, contracts) of that module, with -pl
#   docs/openapi, docs/asyncapi    contracts (lint)
#   infra/terraform                terraform (fmt, validate, terraform test)
#   deploy/local, deploy/kind      local stack, kind (smoke tests)
#   deploy/aws                     kind and ad: the node scripts restore the TLS certificate of a backup against a real
#                                  cert-manager (make kind-tls-test) and its directory against a real Samba AD and
#                                  Keycloak (make ad-backup-test)
#   deploy/local, deploy/keycloak  e2e and load (k6) too: they are the stack and the realm both suites run on, so the part
#                                  that carries them shows the four kinds of tests (unit, functional, e2e, load)
#   api-gateway, config-server,
#   discovery-service, ms-donors,
#   ms-appointments, e2e-tests     e2e (the suite through the gateway, on the stack built from qa)
#   api-gateway, ms-donors,
#   ms-appointments, load-tests    load (k6): the gate profile and the short scripts of ms-appointments
#   ms-cold-chain,
#   coldchain-simulator            cold chain (its e2e classes and short k6 scripts, on its own stack with n8n)
#   deploy/n8n, deploy/ad,
#   deploy/helm, deploy/keycloak   n8n, ad, helm, keycloak (their checks against the real services)
# A job that does not apply is not in the list. A part that carries nothing with tests gets the job "none", which fails.
test_plan() {
  local files mods="" m ci=false jobs=()
  files=$(cat)
  has() { grep -qE "$1" <<<"$files"; }
  for m in yawar-platform config-server discovery-service api-gateway ms-donors ms-appointments ms-cold-chain coldchain-simulator; do
    if has "^$m/"; then mods+="${mods:+,}$m"; fi
  done
  if has '^\.github/'; then ci=true; fi
  json() { printf '{"kind":"%s","name":"%s","modules":"%s","scripts":"%s"}' "$1" "$2" "${3:-}" "${4:-false}"; }
  if [ -n "$mods" ] || [ "$ci" = true ]; then
    jobs+=("$(json unit unit "$mods" "$ci")" "$(json functional functional "$mods" "$ci")")
  fi
  if has '^docs/(openapi|asyncapi)/'; then jobs+=("$(json contracts contracts)"); fi
  if has '^infra/terraform/'; then jobs+=("$(json terraform terraform)"); fi
  if has '^deploy/local/'; then jobs+=("$(json local 'local stack')"); fi
  if has '^deploy/(kind|aws)/'; then jobs+=("$(json kind kind)"); fi
  if has '^(api-gateway|config-server|discovery-service|ms-donors|ms-appointments|e2e-tests|deploy/local|deploy/keycloak)/'; then jobs+=("$(json e2e e2e)"); fi
  if has '^(api-gateway|ms-donors|ms-appointments|load-tests|deploy/local|deploy/keycloak)/'; then jobs+=("$(json load 'load (k6)' "$mods")"); fi
  if has '^(ms-cold-chain|coldchain-simulator)/'; then jobs+=("$(json coldchain 'cold chain')"); fi
  if has '^deploy/n8n/'; then jobs+=("$(json n8n n8n)"); fi
  if has '^deploy/(ad|aws)/'; then jobs+=("$(json ad ad)"); fi
  if has '^deploy/helm/'; then jobs+=("$(json helm helm)"); fi
  if has '^deploy/keycloak/'; then jobs+=("$(json keycloak keycloak)"); fi
  [ ${#jobs[@]} -gt 0 ] || jobs+=("$(json none 'no tests apply')")
  local IFS=,
  echo "[${jobs[*]}]"
}

# The shell tests of .github/scripts as "<name>::<command>" for junit-cases.sh: the unit ones need nothing but the scripts and
# the tools of the runner, the functional ones use real services (PostgreSQL in Docker) or the git history of the repository.
scripts_tests() { # unit | functional
  local s
  case ${1:-} in
    unit)
      for s in check-executable-scripts lint-scripts test-blood-key test-stable-secrets test-environment-down test-deploy-data test-env-commands test-image-tags test-platform-release test-require-tests; do
        echo "$s::.github/scripts/$s.sh"
      done ;;
    functional)
      for s in test-db-backup test-build-cache test-release-parts; do echo "$s::.github/scripts/$s.sh"; done ;;
    *) die "usage: $0 scripts-tests unit|functional" ;;
  esac
}

# Why a kind of test does not apply to a part, for the "Test evidence" table of its pull request.
not_applicable() { # <unit|functional|contracts|e2e|load>  (files on stdin)
  local files
  files=$(cat)
  has() { grep -qE "$1" <<<"$files"; }
  if has '^infra/terraform/'; then echo "infrastructure code, covered by terraform test"
  elif has '^yawar-platform/'; then echo "library, it serves no traffic"
  elif has '^(ms-cold-chain|coldchain-simulator)/'; then echo "run by the cold chain job, on its own stack (see the other checks)"
  elif has '^\.github/'; then echo "CI code, it serves no traffic (its shell tests are the unit and functional ones)"
  elif has '^deploy/(helm|keycloak|n8n|ad|local|kind|aws)/'; then echo "deployment code, checked against the real service (see the other checks)"
  elif has '^(docs|load-tests)/'; then echo "documentation and load profiles, no code of this kind"
  else echo "no code of this kind in this part"; fi
}

# The "Test evidence" table of the pull request of a part: what each kind of test ran, from the "<job> results" checks of
# <sha> (or what will run, without one), and why a kind does not apply. Needs GH_TOKEN and GITHUB_REPOSITORY.
evidence() { # <pr> [sha]
  local pr=${1:?usage: $0 evidence <pr> [sha]} sha=${2:-} files plan runs="" row what name title n other=""
  files=$(pr_files "$pr")
  plan=$(test_plan <<<"$files")
  if [ -n "$sha" ]; then
    runs=$("${gh[@]}" api "repos/${GITHUB_REPOSITORY:?}/commits/$sha/check-runs?per_page=100" \
      --jq '.check_runs[] | "\(.name)\t\(.output.title // "")"')
  fi
  tests_of() { # <job name> -> "ran N tests" | "runs in this pull request"
    title=$(awk -F'\t' -v n="$1 results" '$1 == n {print $2; exit}' <<<"$runs")
    if [ -z "$title" ]; then echo "runs in this pull request"; return; fi
    n=$(grep -oE '[0-9]+ (passed|failed|skipped)' <<<"$title" | awk '{s += $1} END {print s + 0}')
    echo "ran $n tests ($title)"
  }
  echo "| Tests | Evidence |"
  echo "|---|---|"
  for row in "unit:unit" "functional:functional" "contracts:contracts" "e2e:e2e" "load:load (k6)"; do
    what=${row%%:*}
    name=${row#*:}
    if grep -q "\"kind\":\"$what\"" <<<"$plan"; then
      echo "| $what | $(tests_of "$name") |"
    else
      echo "| $what | not applicable: $(not_applicable <<<"$files") |"
    fi
  done
  for row in "terraform:terraform" "local:local stack" "kind:kind" "coldchain:cold chain" "n8n:n8n" "ad:ad" "helm:helm" "keycloak:keycloak"; do
    what=${row%%:*}
    name=${row#*:}
    if grep -q "\"kind\":\"$what\"" <<<"$plan"; then other+="${other:+; }$name: $(tests_of "$name")"; fi
  done
  echo "| other checks | ${other:-none for this part} |"
}

# "<head branch> <pr number>" of the pull request release/production-<n> that brought the commit; empty for anything else.
part_of_commit() {
  local sha=${1:?usage: $0 mode <sha>}
  "${gh[@]}" api "repos/${GITHUB_REPOSITORY:?}/commits/$sha/pulls" --jq '.[] | "\(.head.ref) \(.number)"' |
    { grep -E '^release/production-[1-9][0-9]* ' || true; } | head -1
}

# What the deployment of production does with a commit. The pull request that brought it decides: release/production-<n> is
# a part, anything else (qa) the normal flow, which production only deploys when its files are those of a qa run
# (find-verified-run.sh). The parts are merged in any order, so the decision is taken on the merged commit and not on the
# number: a part applies Terraform when it brings Terraform files and the group is then the one of qa; it deploys the
# platform when it brings files of the chart group or of the code the platform runs and, with it, production has all of
# them as qa has them (the part that completes the platform, whichever it is).
mode() { # <sha>
  local sha=${1:?usage: $0 mode <sha>} line branch pr files kind=verify platform
  line=$(part_of_commit "$sha")
  [ -n "$line" ] || { echo "full - -"; return; }
  read -r branch pr <<<"$line"
  files=$(pr_files "$pr")
  touches() { local p; for p in "$@"; do grep -q "^${p%/}/" <<<"$files" && return 0; done; return 1; }
  # shellcheck disable=SC2086  # the prefixes are paths without spaces
  if touches $TERRAFORM_PATHS && git diff --quiet "$sha" "$QA" -- $TERRAFORM_PATHS; then kind=terraform; fi
  mapfile -t platform < <(platform_code; tr ' ' '\n' <<<"$CHART_PATHS")
  if touches "${platform[@]}" && git diff --quiet "$sha" "$QA" -- "${platform[@]}"; then kind=platform; fi
  echo "$kind ${branch##*-} $pr"
}

# The files a qa run must have unchanged to verify what production deploys: the whole group for Terraform, the platform
# services and their chart for the platform, the files of the part otherwise.
verify_paths() { # <mode> <pr>
  case ${1:?usage: $0 verify-paths <mode> <pr>} in
    terraform) tr ' ' '\n' <<<"$TERRAFORM_PATHS" ;;
    platform) platform_code; tr ' ' '\n' <<<"$CHART_PATHS" ;;
    *) pr_files "${2:?pr}" | sed 's/^/:(literal)/' ;;
  esac
}

# Platform deployment: only the platform services. The microservices and the web come with later parts and stay at 0 replicas.
# deploy.yml passes these arguments to Helm and test-platform-release.sh renders the chart with them.
platform_helm_args() { echo "--set ms-donors.replicaCount=0 --set ms-appointments.replicaCount=0 --set ms-cold-chain.replicaCount=0 --set web.replicaCount=0"; }

# "true" when ci builds and tests nothing on the commit itself: a PR from release/production-<n> into production (from
# this repository) or the push that merged one into production. Their files are checked against qa by branch-guard
# (verify); the PR tests what it touches on the commit of qa (ci-part), the push tests nothing again.
ci_scope() { # <event> <base> <head> <head repository> <ref name> <sha>
  local event=${1:-} base=${2:-} head=${3:-} head_repo=${4:-} ref=${5:-} sha=${6:-}
  case $event in
    pull_request)
      if [[ $base == production && $head =~ $PART_RE && $head_repo == "${GITHUB_REPOSITORY:?}" ]]; then echo true; else echo false; fi ;;
    push)
      if [ "$ref" = production ] && [ -n "$(part_of_commit "$sha")" ]; then echo true; else echo false; fi ;;
    *) echo false ;;
  esac
}

release_version() {
  local sha=${1:?usage: $0 release-version <sha>} line
  line=$(part_of_commit "$sha")
  if [ -n "$line" ]; then
    echo "${line%% *} is a part of the promotion: no tag and no release, they come with the last part (the merge from qa)." >&2
    return 0
  fi
  "$script_dir/next-version.sh" "$sha"
}

case ${1:-} in
  list) list ;;
  files) load_plan; part_files "${2:?usage: $0 files <n>}" ;;
  count) count ;;
  title) title "${2:-}" ;;
  create) create "${2:-}" ;;
  update) update "${2:-}" ;;
  original-prs) original_prs "${2:-}" ;;
  verify) verify "${2:-HEAD}" ;;
  check-size) check_size "${2:-HEAD}" ;;
  mode) mode "${2:-}" ;;
  release-version) release_version "${2:-}" ;;
  ci-scope) shift; ci_scope "$@" ;;
  ci-part) shift; ci_part "$@" ;;
  pr-files) pr_files "${2:-}" ;;
  test-plan) test_plan ;;
  scripts-tests) scripts_tests "${2:-}" ;;
  not-applicable) not_applicable ;;
  evidence) evidence "${2:-}" "${3:-}" ;;
  verify-paths) verify_paths "${2:-}" "${3:-}" ;;
  platform-helm-args) platform_helm_args ;;
  qa-sha) qa_sha ;;
  *) sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//' >&2; exit 2 ;;
esac
