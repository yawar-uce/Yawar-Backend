#!/usr/bin/env bash
# First promotion to production in N parts (YAW-29, docs/BRANCHING.md). The files that differ between origin/production
# and origin/qa are put in a logical order (the groups below: CI, Maven and docs, Terraform, api-gateway, ...) and cut into
# parts of 40 to 50 files. Every part but the last is a PR from release/production-<n>; the last one is the normal PR
# qa -> production with what is left. Every part brings files that are identical to origin/qa.
#
# The plan is recomputed from what production does not have yet, so it follows qa when a fix lands and its numbers go on from
# the parts already merged (a commit "🚀 release(production): part <n> of <N> — ..." or a merged release/production-<n>).
# Parts are planned up to PLAN_FILES (48) files, the margin absorbs the small fixes that qa receives while they are sent
# one at a time; a part never has more than MAX_FILES (50), and branch-guard refuses it otherwise. A Java module is not split
# between two parts when a cut between modules is close to the even one; one that is bigger than a part (api-gateway,
# yawar-platform, ms-donors) is split, and then every part that carries a piece of it runs the tests of the module.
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
#        release-parts.sh verify [head]          branch-guard: at most 50 files differ from production, all of them are
#                                                the ones of qa, and qa has a successful deployment
#        release-parts.sh check-size [head]      branch-guard of qa -> production: at most 50 files before the first release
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
# Env: GH_TOKEN, GITHUB_REPOSITORY (verify, mode, pr-files). Tests: GH (command of gh), QA_REF, PRODUCTION_REF, NO_FETCH.
set -euo pipefail

QA=${QA_REF:-origin/qa}
PRODUCTION=${PRODUCTION_REF:-origin/production}
MAX_FILES=50
MIN_FILES=40
PLAN_FILES=48
read -ra gh <<<"${GH:-gh}"
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

die() { echo "::error::$*" >&2; exit 1; }

# The logical order of the parts. index, key, what a part that ends the group deploys, name, path prefixes ('.' = the files of
# the repository root, '*' = whatever is left). A part deploys Terraform (or the platform) when it carries the last file of
# that group: from then on production has all of it.
groups() {
  printf '%s\t%s\t%s\t%s\t%s\n' \
    1 ci none 'CI' '.github/' \
    2 maven none 'root Maven, docs, load-tests, local and kind' '. .mvn/ docs/ load-tests/ deploy/local/ deploy/kind/' \
    3 terraform terraform 'Terraform' 'infra/' \
    4 gateway none 'api-gateway' 'api-gateway/' \
    5 services none 'config-server, discovery-service and e2e-tests' 'config-server/ discovery-service/ e2e-tests/' \
    6 n8n none 'n8n and AD' 'deploy/n8n/ deploy/ad/' \
    7 platform none 'yawar-platform' 'yawar-platform/' \
    8 helm platform 'AWS scripts, Helm and Keycloak' 'deploy/aws/ deploy/helm/ deploy/keycloak/' \
    9 donors none 'ms-donors' 'ms-donors/' \
    10 other none 'other files' '*'
}

# The code that the platform deployment runs: its images come from a qa run whose code is the one now in production.
platform_code() { printf '%s\n' api-gateway config-server discovery-service yawar-platform; }

group_prefixes() { groups | awk -F'\t' -v k="$1" '$2 == k {print $5}'; }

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

# The part that production has already: the highest "part <n> of <N>" of its history.
merged_parts() {
  local n
  n=$({
    git log "$PRODUCTION" --format=%s 2>/dev/null | sed -n 's/^🚀 release(production): part \([0-9][0-9]*\) of [0-9][0-9]* .*/\1/p'
    git log "$PRODUCTION" --format=%s 2>/dev/null | sed -n 's#^Merge pull request \#[0-9]* from [^/]*/release/production-\([0-9][0-9]*\)$#\1#p'
  } | sort -n | tail -1)
  echo "${n:-0}"
}

# PLAN: "<part>\t<group>\t<path>" for every file production lacks, M parts already in production, N the last part, TOTAL files.
# The files are in the order of the groups and of the folders of each group (a module is one unit), and cut in
# k = ceil(total / 48) parts of 40 to 50 files with about the same size. A cut falls between two units (a module is not split
# between two parts) whenever one is close enough to the even cut; a unit that does not fit (api-gateway, ms-donors) is split.
PLAN=
M=0
N=0
TOTAL=0
load_plan() {
  [ -z "${PLAN_LOADED:-}" ] || return 0
  PLAN_LOADED=1
  M=$(merged_parts)
  local stream k
  stream=$(changed | classify | LC_ALL=C sort -t$'\t' -k1,1n -k3,3n -k2,2)
  TOTAL=$(grep -c . <<<"$stream" || true)
  N=$M
  PLAN=
  [ "$TOTAL" -gt 0 ] || return 0
  k=$(((TOTAL + PLAN_FILES - 1) / PLAN_FILES))
  N=$((M + k))
  PLAN=$(awk -F'\t' -v m="$M" -v k="$k" -v t="$TOTAL" -v lowest="$MIN_FILES" -v highest="$MAX_FILES" '
    { group[NR] = $1; path[NR] = $2; unit = $1 "." $3; if (NR > 1 && unit != last) boundary[NR - 1] = 1; last = unit }
    END {
      boundary[t] = 1
      prev = 0
      for (i = 1; i <= k; i++) {
        if (i == k) { cut[i] = t; break }
        target = int(i * t / k + 0.5)
        lo = prev + lowest; hi = prev + highest
        # what is left must still fit in the parts that are left
        if (lo < t - (k - i) * highest) lo = t - (k - i) * highest
        if (hi > t - (k - i) * lowest) hi = t - (k - i) * lowest
        if (lo > hi) { lo = target; hi = target }
        pick = 0
        for (d = 0; d <= highest && !pick; d++) {
          if (target - d >= lo && target - d <= hi && boundary[target - d]) pick = target - d
          else if (target + d >= lo && target + d <= hi && boundary[target + d]) pick = target + d
        }
        if (!pick) pick = (target < lo ? lo : (target > hi ? hi : target))
        cut[i] = pick; prev = pick
      }
      part = 1
      for (n = 1; n <= t; n++) { while (n > cut[part]) part++; print (m + part) "\t" group[n] "\t" path[n] }
    }' <<<"$stream")
}

part_files() { awk -F'\t' -v n="$1" '$1 == n {print $3}' <<<"$PLAN"; }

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

# verify | terraform | platform | full. The last part is the merge from qa: the normal flow, with the tag.
part_deploy() {
  local n=$1 idx key deploy name prefixes last kind=verify
  if [ "$n" -ge "$N" ]; then echo full; return; fi
  while IFS=$'\t' read -r idx key deploy name prefixes; do
    [ "$deploy" != none ] || continue
    last=$(awk -F'\t' -v g="$idx" '$2 == g {p = $1} END {print p}' <<<"$PLAN")
    if [ "$last" = "$n" ] && { [ "$deploy" = platform ] || [ "$kind" = verify ]; }; then kind=$deploy; fi
  done < <(groups)
  echo "$kind"
}

list() {
  load_plan
  local n
  for ((n = M + 1; n <= N; n++)); do
    printf '%s\t%s\t%s\t%s\n' "$n" "$(part_files "$n" | grep -c . || true)" "$(part_deploy "$n")" "$(part_topic "$n")"
  done
}

count() {
  load_plan
  local n files deploy
  [ "$M" -eq 0 ] || echo "Parts 1 to $M are already in production."
  printf '%-5s %6s  %-9s %s\n' part files deploys contents
  for ((n = M + 1; n <= N; n++)); do
    files=$(part_files "$n" | grep -c . || true)
    deploy=$(part_deploy "$n")
    [ "$deploy" != verify ] || deploy=verifies
    [ "$deploy" != full ] || deploy="full + tag"
    printf '%-5s %6s  %-9s %s%s\n' "$n of $N" "$files" "$deploy" "$(part_topic "$n")" \
      "$([ "$files" -le "$MAX_FILES" ] || echo "  <-- over $MAX_FILES")"
  done
  echo "total: $TOTAL files differ between $PRODUCTION and $QA, in $((N - M)) parts of at most $MAX_FILES (planned up to $PLAN_FILES)"
}

title() {
  load_plan
  [[ ${1:-} =~ ^[1-9][0-9]*$ ]] && [ "$1" -gt "$M" ] && [ "$1" -le "$N" ] || die "part $1 is not one of the parts left ($((M + 1)) to $N)"
  echo "🚀 release(production): part $1 of $N — $(part_topic "$1")"
}

create() {
  load_plan
  [[ ${1:-} =~ ^[1-9][0-9]*$ ]] || die "the part must be a number: make release-parts lists them"
  [ "$1" -gt "$M" ] || die "part $1 is already in production (parts 1 to $M)"
  [ "$1" -le "$N" ] || die "there is no part $1: the last one is $N"
  [ "$1" -lt "$N" ] || die "part $N is the last one: it is the PR qa -> production, not a branch"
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
  [ "$1" -gt "$M" ] && [ "$1" -lt "$N" ] || die "part $1 is not a branch of the plan (parts $((M + 1)) to $((N - 1)))"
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

verify() {
  local head=${1:-HEAD} files different run
  mapfile -d '' -t files < <(GIT_LITERAL_PATHSPECS=1 git diff --name-only --no-renames -z "$PRODUCTION" "$head")
  [ ${#files[@]} -le "$MAX_FILES" ] || die "${#files[@]} files differ from $PRODUCTION: a part has at most $MAX_FILES (make release-parts)."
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

# The last part (qa -> production) is a normal PR, but the first release must not be bigger than a part either.
check_size() {
  local head=${1:-HEAD} files
  if git tag --list 'v[0-9]*' | grep -q .; then
    echo "There is already a version tag: not the first promotion, no limit."
    return 0
  fi
  files=$(git diff --name-only --no-renames "$PRODUCTION" "$head" | grep -c . || true)
  [ "$files" -le "$MAX_FILES" ] || die "the last part has $files files (the maximum is $MAX_FILES): send another part before it."
  echo "$files files: within the $MAX_FILES of a part."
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
# order unit, functional, contracts, terraform, local stack, kind, e2e, load (k6), n8n, ad, helm, keycloak:
#   .github/                       unit (test-*.sh) and functional (the ones with real services: PostgreSQL, build cache, parts)
#   <module>/ (a Java module)      unit, functional (IT, acceptance, contracts) of that module, with -pl
#   docs/openapi, docs/asyncapi    contracts (lint)
#   infra/terraform                terraform (fmt, validate, terraform test)
#   deploy/local, deploy/kind      local stack, kind (smoke tests)
#   api-gateway, config-server,
#   discovery-service, ms-donors,
#   e2e-tests                      e2e (the suite through the gateway, on the stack built from qa)
#   api-gateway, ms-donors,
#   load-tests                     load (k6), the gate profile
#   deploy/n8n, deploy/ad,
#   deploy/helm, deploy/keycloak   n8n, ad, helm, keycloak (their checks against the real services)
# A job that does not apply is not in the list. A part that carries nothing with tests gets the job "none", which fails.
test_plan() {
  local files mods="" m ci=false jobs=()
  files=$(cat)
  has() { grep -qE "$1" <<<"$files"; }
  for m in yawar-platform config-server discovery-service api-gateway ms-donors; do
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
  if has '^deploy/kind/'; then jobs+=("$(json kind kind)"); fi
  if has '^(api-gateway|config-server|discovery-service|ms-donors|e2e-tests)/'; then jobs+=("$(json e2e e2e)"); fi
  if has '^(api-gateway|ms-donors|load-tests)/'; then jobs+=("$(json load 'load (k6)')"); fi
  if has '^deploy/n8n/'; then jobs+=("$(json n8n n8n)"); fi
  if has '^deploy/ad/'; then jobs+=("$(json ad ad)"); fi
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
      for s in check-executable-scripts test-blood-key test-image-tags test-platform-release test-require-tests; do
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
  elif has '^\.github/'; then echo "CI code, it serves no traffic (its shell tests are the unit and functional ones)"
  elif has '^deploy/(helm|keycloak|n8n|ad|local|kind)/'; then echo "deployment code, checked against the real service (see the other checks)"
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
  for row in "terraform:terraform" "local:local stack" "kind:kind" "n8n:n8n" "ad:ad" "helm:helm" "keycloak:keycloak"; do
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
# (find-verified-run.sh). A part deploys Terraform (or the platform) when it carries the last file of that group: the files
# of the group in the commit are then the ones of qa.
mode() { # <sha>
  local sha=${1:?usage: $0 mode <sha>} line branch pr files kind=verify idx key deploy name prefixes
  line=$(part_of_commit "$sha")
  [ -n "$line" ] || { echo "full - -"; return; }
  read -r branch pr <<<"$line"
  files=$(pr_files "$pr" | classify)
  while IFS=$'\t' read -r idx key deploy name prefixes; do
    [ "$deploy" != none ] || continue
    grep -qE "^$idx"$'\t' <<<"$files" || continue
    # shellcheck disable=SC2086  # the prefixes are paths without spaces
    git diff --quiet "$sha" "$QA" -- $prefixes || continue
    if [ "$deploy" = platform ] || [ "$kind" = verify ]; then kind=$deploy; fi
  done < <(groups)
  echo "$kind ${branch##*-} $pr"
}

# The files a qa run must have unchanged to verify what production deploys: the whole group for Terraform, the platform
# services and their chart for the platform, the files of the part otherwise.
verify_paths() { # <mode> <pr>
  case ${1:?usage: $0 verify-paths <mode> <pr>} in
    terraform) group_prefixes terraform | tr ' ' '\n' ;;
    platform) platform_code; group_prefixes helm | tr ' ' '\n' ;;
    *) pr_files "${2:?pr}" | sed 's/^/:(literal)/' ;;
  esac
}

# Platform deployment: only the platform services. ms-donors and the web come with later parts and stay at 0 replicas.
# deploy.yml passes these arguments to Helm and test-platform-release.sh renders the chart with them.
platform_helm_args() { echo "--set ms-donors.replicaCount=0 --set web.replicaCount=0"; }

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
