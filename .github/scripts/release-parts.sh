#!/usr/bin/env bash
# First promotion to production in 8 parts (YAW-29, docs/BRANCHING.md): parts 1 to 7 are PRs from release/production-<n>,
# part 8 is the normal merge from qa. Every part brings files that are identical to origin/qa.
#
# Usage: release-parts.sh list                   <part> <what production runs> <contents>, one line per part
#        release-parts.sh paths <n>              pathspecs of part n (1..7)
#        release-parts.sh verify-paths <n>       pathspecs that a qa run must have unchanged to verify part n
#        release-parts.sh count                  files left in each part (origin/qa against origin/production)
#        release-parts.sh create <n>             local branch release/production-<n> (1..7), no commit, no push
#        release-parts.sh verify [head]          branch-guard: every file that differs from production is the one of qa,
#                                                and qa has a successful deployment
#        release-parts.sh mode <sha>             "<full|verify|terraform|platform> <part|->" of a commit pushed to production
#        release-parts.sh release-version <sha>  the version to tag: empty for parts 1 to 7, next-version.sh for the rest
#        release-parts.sh ci-scope <event> <base> <head> <head repo> <ref name> <sha>
#                                                "true" when ci builds and tests nothing (a part, or its merge into production)
#        release-parts.sh platform-helm-args     Helm arguments of part 6 (ms-donors and the web at 0 replicas)
#        release-parts.sh ci-part <event> <base> <head> <head repo>
#                                                n (1..7) when ci tests the modules of part n on qa, otherwise nothing
#        release-parts.sh test-jobs <n>          ci jobs that test part n, as ",job,job," (see part_tests)
#        release-parts.sh test-modules <n>       Maven modules (-pl) that part n tests, empty when it has no Java
#        release-parts.sh qa-sha                 the commit of origin/qa the parts are cut from (needs a successful deployment)
#        release-parts.sh part-gate <jobs> <job>=<result>...
#                                                fails unless every job of the list succeeded (the `ci` gate of a part)
#        release-parts.sh ci-part <event> <base> <head> <head repo>
#                                                n (1..7) when ci must test the modules of part n on qa, otherwise nothing
#        release-parts.sh test-jobs <n>          ci jobs that test part n, as ,job,job, (security contracts terraform unit functional keycloak helm)
#        release-parts.sh test-modules <n>       Maven modules (-pl) that part n tests, empty for the parts without Java
#        release-parts.sh qa-sha                 the commit of origin/qa the parts are cut from, if it has a successful deployment
#        release-parts.sh part-gate <jobs> <job>=<result>...
#                                                fails unless every job of the list succeeded (the  gate of a part)
# Env: GH_TOKEN, GITHUB_REPOSITORY (verify, mode). Tests: GH (command of gh), QA_REF, PRODUCTION_REF, NO_FETCH.
set -euo pipefail

QA=${QA_REF:-origin/qa}
PRODUCTION=${PRODUCTION_REF:-origin/production}
MAX_FILES=65
read -ra gh <<<"${GH:-gh}"
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

die() { echo "::error::$*" >&2; exit 1; }
part_number() { [[ ${1:-} =~ ^[1-7]$ ]] || die "the part must be a number from 1 to 7 (part 8 is the merge from qa)"; }

# part, what the deployment of production does with it, contents
parts() {
  printf '%s\t%s\t%s\n' \
    1 none 'base: .github, root files and Maven, docs, load-tests' \
    2 terraform 'infra: infra/, deploy/aws, deploy/local, deploy/kind' \
    3 none 'api-gateway' \
    4 none 'config-server, discovery-service, e2e-tests, deploy/n8n, deploy/ad' \
    5 none 'yawar-platform' \
    6 platform 'deploy/helm, deploy/keycloak' \
    7 none 'ms-donors, first half: domain, application ports, persistence, migrations' \
    8 full 'qa to production: everything else, including the second half of ms-donors'
}

part_paths() {
  case $1 in
    1) printf '%s\n' .github .mvn docs load-tests ':(glob)*' ;;   # (glob)* = the files of the repository root
    2) printf '%s\n' infra deploy/aws deploy/local deploy/kind ;;
    3) printf '%s\n' api-gateway ;;
    4) printf '%s\n' config-server discovery-service e2e-tests deploy/n8n deploy/ad ;;
    5) printf '%s\n' yawar-platform ;;
    6) printf '%s\n' deploy/helm deploy/keycloak ;;
    7) printf '%s\n' ms-donors/src/main/java/ec/yawar/donors/domain \
         ms-donors/src/main/java/ec/yawar/donors/application/port \
         ms-donors/src/main/java/ec/yawar/donors/infrastructure/persistence \
         ms-donors/src/main/resources/db/migration \
         ms-donors/src/test/java/ec/yawar/donors/domain \
         ms-donors/src/test/java/ec/yawar/donors/infrastructure/persistence ;;
  esac
}

# Part 6 deploys the platform services: their images come from a qa run whose code is the one now in production.
verify_paths() {
  if [ "$1" = 6 ]; then
    printf '%s\n' api-gateway config-server discovery-service yawar-platform deploy/helm deploy/keycloak
  else
    part_paths "$1"
  fi
}

# part, ci jobs that test it (ci.yml), Maven modules that it tests (-pl <modules> -am)
part_tests() {
  printf %st%st%sn     1 ,security,contracts,      2 ,terraform,      3 ,unit,functional, api-gateway     4 ,unit,functional,keycloak, config-server,discovery-service     5 ,unit,functional, yawar-platform     6 ,helm,keycloak,      7 ,unit,functional, ms-donors
}

# What ci runs on qa for parts 1 to 7 (YAW-29): part, ci jobs, Maven modules. `unit` and `functional` run
# `mvnw -pl <modules> -am verify`; the other jobs are the ones of ci.yml with the same name (helm = test-platform-release.sh,
# keycloak = test_realm.py against Keycloak from the compose stack).
part_tests() {
  printf '%s\t%s\t%s\n' \
    1 ,security,contracts, - \
    2 ,terraform, - \
    3 ,unit,functional, api-gateway \
    4 ,unit,functional,keycloak, config-server,discovery-service \
    5 ,unit,functional, yawar-platform \
    6 ,helm,keycloak, - \
    7 ,unit,functional, ms-donors
}

part_test_field() { # <n> <field 2|3>
  part_number "$1"
  part_tests | awk -F'\t' -v n="$1" -v f="$2" '$1 == n { print ($f == "-" ? "" : $f) }'
}

changed() { git diff --name-only --no-renames "$PRODUCTION" "$QA" "$@"; }

count() {
  local n kind title files covered="" all list
  all=$(changed | sort -u)
  printf '%-5s %6s  %-10s %s\n' part files deploy contents
  while IFS=$'\t' read -r n kind title; do
    if [ "$n" = 8 ]; then
      files=$(comm -23 <(printf '%s\n' "$all") <(printf '%s' "$covered" | sort -u) | grep -c . || true)
    else
      mapfile -t paths < <(part_paths "$n")
      list=$(changed -- "${paths[@]}")
      covered+="$list"$'\n'
      files=$(grep -c . <<<"$list" || true)
    fi
    printf '%-5s %6s  %-10s %s%s\n' "$n" "$files" "$kind" "$title" "$([ "$files" -le "$MAX_FILES" ] || echo "  <-- over $MAX_FILES")"
  done < <(parts)
  echo "total: $(grep -c . <<<"$all" || true) files differ between $PRODUCTION and $QA"
}

create() {
  part_number "${1:-}"
  local branch=release/production-$1
  git diff --quiet && git diff --cached --quiet || die "the working tree has changes: commit or stash them first"
  [ -n "${NO_FETCH:-}" ] || git fetch -q origin qa production
  git show-ref --verify --quiet "refs/heads/$branch" && die "$branch already exists"
  git switch -q --no-track -c "$branch" "$PRODUCTION"
  mapfile -t paths < <(part_paths "$1")
  # git checkout origin/qa -- <the files of the part that differ>: a folder that qa no longer has would make a plain
  # `git checkout origin/qa -- <folder>` fail.
  git diff --name-only -z --diff-filter=ACMRT "$PRODUCTION" "$QA" -- "${paths[@]}" | xargs -0 -r git checkout "$QA" --
  # checkout does not delete: what qa removed must go too, or the part would not be identical to qa.
  git diff --name-only -z --diff-filter=D "$PRODUCTION" "$QA" -- "${paths[@]}" | xargs -0 -r git rm -q --
  local files
  files=$(git diff --cached --name-only | grep -c . || true)
  echo "$branch: $files files of part $1 from $QA, staged on top of $PRODUCTION."
  [ "$files" -le "$MAX_FILES" ] || echo "WARNING: more than $MAX_FILES files; the PR will be hard to review." >&2
  echo "Next: review, git commit -S, git push -u origin $branch, open the PR to production."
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

# n (1..7) when ci tests the modules of part n: a PR from release/production-<n> of this repository into production.
ci_part() { # <event> <base> <head> <head repository>
  local event=${1:-} base=${2:-} head=${3:-} head_repo=${4:-}
  if [[ $event == pull_request && $base == production && $head =~ ^release/production-([1-7])$ && $head_repo == "${GITHUB_REPOSITORY:?}" ]]; then
    echo "${BASH_REMATCH[1]}"
  fi
}

# The `ci` gate of a part: every job that tests it must have succeeded (a skipped one counts as failed).
part_gate() { # <,job,job,> <job>=<result>...
  local jobs=${1:-} pair job result failed=0
  shift
  for job in ${jobs//,/ }; do
    result=missing
    for pair in "$@"; do [ "${pair%%=*}" = "$job" ] && result=${pair#*=}; done
    if [ "$result" != success ]; then
      echo "The job $job of this part did not succeed ($result)" >&2
      failed=1
    fi
  done
  [ -n "${jobs//,/}" ] || die "no job is required for this part"
  return $failed
}

# The pull request that brought the commit decides: release/production-<n> is a part, anything else (qa) the normal flow,
# which production only deploys when its files are those of a qa run (find-verified-run.sh).
mode() {
  local sha=${1:?usage: $0 mode <sha>} refs part
  refs=$("${gh[@]}" api "repos/${GITHUB_REPOSITORY:?}/commits/$sha/pulls" --jq '.[].head.ref')
  part=$({ grep -xE 'release/production-[1-7]' <<<"$refs" || true; } | head -1 | sed 's#.*-##')
  case $part in
    '') echo "full -" ;;
    2) echo "terraform 2" ;;
    6) echo "platform 6" ;;
    *) echo "verify $part" ;;
  esac
}

# Part 6 deploys only the platform services: ms-donors and the web come with later parts and stay at 0 replicas.
# deploy.yml passes these arguments to Helm and test-platform-release.sh renders the chart with them.
platform_helm_args() { echo "--set ms-donors.replicaCount=0 --set web.replicaCount=0"; }

# "true" when ci builds and tests nothing on the commit itself: a PR from release/production-<1..7> into production (from
# this repository) or the push that merged one into production. Their files are checked against qa by branch-guard
# (verify); the PR tests the modules of the part on the commit of qa (ci-part), the push tests nothing again.
ci_scope() { # <event> <base> <head> <head repository> <ref name> <sha>
  local event=${1:-} base=${2:-} head=${3:-} head_repo=${4:-} ref=${5:-} sha=${6:-} out kind
  case $event in
    pull_request)
      if [[ $base == production && $head =~ ^release/production-[1-7]$ && $head_repo == "${GITHUB_REPOSITORY:?}" ]]; then
        echo true
      else
        echo false
      fi ;;
    push)
      if [ "$ref" = production ]; then
        out=$(mode "$sha")
        read -r kind _ <<<"$out"
        if [ "$kind" != full ]; then echo true; else echo false; fi
      else
        echo false
      fi ;;
    *) echo false ;;
  esac
}

release_version() {
  local out kind part
  out=$(mode "${1:?usage: $0 release-version <sha>}")
  read -r kind part <<<"$out"
  if [ "$kind" != full ]; then
    echo "Part $part of 8: no tag and no release, they come with the merge from qa (part 8)." >&2
    return 0
  fi
  "$script_dir/next-version.sh" "$1"
}

case ${1:-} in
  list) parts ;;
  paths) part_number "${2:-}"; part_paths "$2" ;;
  verify-paths) part_number "${2:-}"; verify_paths "$2" ;;
  count) count ;;
  create) create "${2:-}" ;;
  verify) verify "${2:-HEAD}" ;;
  mode) mode "${2:-}" ;;
  release-version) release_version "${2:-}" ;;
  ci-scope) shift; ci_scope "$@" ;;
  platform-helm-args) platform_helm_args ;;
  ci-part) shift; ci_part "$@" ;;
  test-jobs) part_test_field "${2:-}" 2 ;;
  test-modules) part_test_field "${2:-}" 3 ;;
  qa-sha) qa_sha ;;
  part-gate) shift; part_gate "$@" ;;
  *) sed -n '2,/^set -euo/p' "$0" | sed '$d; s/^# \{0,1\}//' >&2; exit 2 ;;
esac
