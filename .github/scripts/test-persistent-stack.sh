#!/usr/bin/env bash
# Tests of persistent-stack.sh and of the order of deploy.yml (YAW-350, YAW-354): before the persistent root is applied,
# the pipeline finds by itself what already exists (Elastic IPs by Name tag, ECR repositories by name) and passes it as
# the import variables; the root of the environment is never applied before the persistent one. aws is a fake that
# answers from files; no terraform, no AWS.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
script=$root/.github/scripts/persistent-stack.sh
deploy=$root/.github/workflows/deploy.yml
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
eq() { # <description> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "ok   $1"; else echo "FAIL $1: expected '$2', got '$3'"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }

# aws: $FAKE/addresses holds "<Name tag> <allocation id>" lines, $FAKE/repositories one repository name per line and
# $FAKE/state-keys the objects of the state bucket. Text output as the real CLI: the values of a list on one line.
cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
echo "ARGS $*" >>"$FAKE/calls"
case "$*" in
  "ec2 describe-addresses "*)
    name=$(sed -n 's/.*Name=tag:Name,Values=\([^ ]*\).*/\1/p' <<<"$*")
    awk -v name="$name" '$1 == name { printf "%s%s", sep, $2; sep = "\t" } END { if (sep) print "" }' "$FAKE/addresses" ;;
  "ecr describe-repositories "*) paste -sd '\t' "$FAKE/repositories" ;;
  "s3api head-object "*)
    key=$(sed -n 's/.*--key \([^ ]*\).*/\1/p' <<<"$*")
    grep -qxF "$key" "$FAKE/state-keys" || { echo "An error occurred (404) when calling the HeadObject operation: Not Found" >&2; exit 254; } ;;
  *) echo "unexpected: aws $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/aws"

# run <log> <subcommand...> [NAME=value ...before --]: persistent-stack.sh with a clean environment
run() {
  local log=$1
  shift
  local vars=()
  while [ $# -gt 0 ] && [ "$1" != -- ]; do vars+=("$1"); shift; done
  shift
  env -i HOME="$work" PATH="$work/bin:$PATH" FAKE="$work" AWS_REGION=us-east-1 "${vars[@]}" "$script" "$@" >"$log" 2>"$log.err"
}
refused() { ! run "$@"; }
reset() { : >"$work/calls"; : >"$work/addresses"; : >"$work/repositories"; : >"$work/state-keys"; }
line() { sed -n "$1p" "$2"; }

# --- found and imported ---
reset
printf '%s\n' "yawar-qa eipalloc-0aaa1111" "yawar-production eipalloc-0bbb2222" >"$work/addresses"
printf '%s\n' yawar/web yawar/ms-donors other/tool >"$work/repositories"
check "qa: the lookup succeeds" run "$work/found.log" -- imports qa
eq "qa: the Elastic IP of the node is imported by its allocation id" \
  'TF_VAR_import_eip_allocation_ids={"public-0":"eipalloc-0aaa1111"}' "$(line 1 "$work/found.log")"
eq "qa: the repositories yawar/* that exist are imported, without the prefix, sorted" \
  'TF_VAR_import_ecr_repositories=["ms-donors","web"]' "$(line 2 "$work/found.log")"
eq "qa: nothing else is printed" 2 "$(wc -l <"$work/found.log" | tr -d ' ')"
check "qa: the address is looked up by the Name tag yawar-qa" contains "Name=tag:Name,Values=yawar-qa " "$work/calls"

reset
printf '%s\n' "yawar-production eipalloc-0bbb2222" "yawar-production-nlb-1 eipalloc-0ccc3333" "yawar-production-bastion eipalloc-0ddd4444" \
  "yawar-qa eipalloc-0aaa1111" >"$work/addresses"
check "production: the lookup succeeds" run "$work/production.log" -- imports production
eq "production: both load balancer zones and the bastion" \
  'TF_VAR_import_eip_allocation_ids={"public-0":"eipalloc-0bbb2222","public-1":"eipalloc-0ccc3333","bastion":"eipalloc-0ddd4444"}' \
  "$(line 1 "$work/production.log")"

reset
printf '%s\n' "yawar-production eipalloc-0bbb2222" "yawar-production-nlb-1 eipalloc-0ccc3333" >"$work/addresses"
check "production before the migration: the lookup succeeds" run "$work/first.log" -- imports production
eq "production before the migration: the two existing addresses; the bastion one will be created" \
  'TF_VAR_import_eip_allocation_ids={"public-0":"eipalloc-0bbb2222","public-1":"eipalloc-0ccc3333"}' "$(line 1 "$work/first.log")"

# --- none found and created ---
reset
check "a new account: the lookup succeeds" run "$work/none.log" -- imports qa
eq "a new account: no Elastic IP to import (Terraform creates it)" 'TF_VAR_import_eip_allocation_ids={}' "$(line 1 "$work/none.log")"
eq "a new account: no repository to import (Terraform creates them)" 'TF_VAR_import_ecr_repositories=[]' "$(line 2 "$work/none.log")"

# --- duplicate tag refused ---
reset
printf '%s\n' "yawar-qa eipalloc-0aaa1111" "yawar-qa eipalloc-0eee5555" >"$work/addresses"
check "two addresses with the same Name tag are refused" refused "$work/duplicate.log" -- imports qa
check "the refusal names the tag" contains "Name tag yawar-qa" "$work/duplicate.log.err"
check "the refusal names both addresses" contains "eipalloc-0aaa1111 eipalloc-0eee5555" "$work/duplicate.log.err"
check "the refusal says that nothing was applied" contains "Nothing was applied" "$work/duplicate.log.err"
eq "a refusal prints no import variable" 0 "$(wc -l <"$work/duplicate.log" | tr -d ' ')"

reset
printf '%s\n' "yawar-qa 203.0.113.10" >"$work/addresses"
check "an answer that is not an allocation id is refused" refused "$work/badid.log" -- imports qa

# --- the variables stay as an override ---
reset
printf '%s\n' "yawar-qa eipalloc-0aaa1111" >"$work/addresses"
printf '%s\n' yawar/web >"$work/repositories"
check "an override: the lookup succeeds" run "$work/override.log" 'TF_VAR_import_eip_allocation_ids={"public-0":"eipalloc-0fff6666"}' -- imports qa
eq "an override of the addresses is passed as given" 'TF_VAR_import_eip_allocation_ids={"public-0":"eipalloc-0fff6666"}' "$(line 1 "$work/override.log")"
check "an override of the addresses skips their lookup" lacks "describe-addresses" "$work/calls"
eq "the repositories are still looked up" 'TF_VAR_import_ecr_repositories=["web"]' "$(line 2 "$work/override.log")"
reset
printf '%s\n' "yawar-qa eipalloc-0aaa1111" >"$work/addresses"
check "an override of the repositories: the lookup succeeds" run "$work/override2.log" 'TF_VAR_import_ecr_repositories=["ms-donors"]' -- imports qa
eq "an override of the repositories is passed as given" 'TF_VAR_import_ecr_repositories=["ms-donors"]' "$(line 2 "$work/override2.log")"
check "an override of the repositories skips their lookup" lacks "describe-repositories" "$work/calls"

# --- it only reads ---
reset
printf '%s\n' "yawar-production eipalloc-0bbb2222" >"$work/addresses"
printf '%s\n' yawar/web >"$work/repositories"
run "$work/reads.log" -- imports production || true
for verb in release-address allocate-address associate-address delete create put- tag-resource; do
  check "the lookup never calls aws ... $verb" lacks "$verb" "$work/calls"
done
check "an unknown environment is refused" refused "$work/env.log" -- imports dev

# --- the root of the environment needs the state of the persistent root ---
reset
check "no persistent state: the root of the environment is not applied" refused "$work/nostate.log" -- require-state qa yawar-tfstate-qa-123456789012
check "the message says which state is missing" contains "s3://yawar-tfstate-qa-123456789012/yawar/qa-persistent/terraform.tfstate" "$work/nostate.log.err"
check "the message says what to do" contains "infra/terraform/envs/qa-persistent" "$work/nostate.log.err"
check "the message says that nothing was applied" contains "Nothing was applied" "$work/nostate.log.err"
echo "yawar/qa/terraform.tfstate" >"$work/state-keys"
check "the state of the environment root does not count" refused "$work/otherstate.log" -- require-state qa yawar-tfstate-qa-123456789012
echo "yawar/qa-persistent/terraform.tfstate" >>"$work/state-keys"
check "with the persistent state the root of the environment is applied" run "$work/state.log" -- require-state qa yawar-tfstate-qa-123456789012
check "production looks for its own state" refused "$work/prodstate.log" -- require-state production yawar-tfstate-production-123456789012

# --- deploy.yml: the persistent root first ---
first() { grep -nF -- "$1" "$deploy" | head -n 1 | cut -d: -f1; }
before() { local a b; a=$(first "$1"); b=$(first "$2"); [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ]; }
check "deploy.yml applies the persistent root" contains 'terraform -chdir="infra/terraform/envs/$ENVIRONMENT-persistent"' "$deploy"
check "deploy.yml looks the imports up before it applies the persistent root" before 'persistent-stack.sh imports "$ENVIRONMENT"' 'persistent apply -input=false -auto-approve'
check "deploy.yml applies the persistent root before the root of the environment" before 'persistent apply -input=false -auto-approve' 'tf apply -input=false -auto-approve'
check "deploy.yml checks the persistent state before it applies the root of the environment" before 'persistent-stack.sh require-state "$ENVIRONMENT" "$bucket"' 'tf apply -input=false -auto-approve'
check "deploy.yml applies the root of the environment after that check" before 'persistent apply -input=false -auto-approve' 'persistent-stack.sh require-state "$ENVIRONMENT" "$bucket"'
# Comments may say the word; no command of the workflow may.
no_destroy_command() { ! grep -vE '^[[:space:]]*#' "$1" | grep -qE '(^|[^[:alnum:]_-])destroy([^[:alnum:]_-]|$)'; }
check "deploy.yml never runs a destroy" no_destroy_command "$deploy"

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
