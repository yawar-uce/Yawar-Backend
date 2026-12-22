#!/usr/bin/env bash
# Tests of the two Terraform states of each environment (YAW-350): the ephemeral root (envs/<env> and the modules it
# calls) is destroyed between lab sessions, so it must own nothing that has to survive; the persistent root
# (envs/<env>-persistent) owns it. Reads the *.tf files only: no terraform, no AWS.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
tf=$root/infra/terraform
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}

# declares <resource type> <dir>: a resource block of that type in the *.tf files of the directory (tests excluded)
declares() { grep -hE "^[[:space:]]*resource[[:space:]]+\"$1\"[[:space:]]" "$2"/*.tf >/dev/null 2>&1; }
lacks() { ! declares "$@"; }

# forgets <address> <file>: a removed block for that address that does not destroy it
forgets() {
  awk -v address="$1" '
    /^removed[[:space:]]*\{/ { inside = 1; from = 0; kept = 0 }
    inside && $1 == "from" && $3 == address { from = 1 }
    inside && $1 == "destroy" && $3 == "false" { kept = 1 }
    inside && /^\}/ { if (from && kept) found = 1; inside = 0 }
    END { exit !found }' "$2"
}

# never_destroys <file>: every removed block of the file keeps the resource
never_destroys() { [ "$(grep -cE '^removed[[:space:]]*\{' "$1")" -eq "$(grep -cE '^[[:space:]]*destroy[[:space:]]*=[[:space:]]*false' "$1")" ]; }

kept=(aws_ecr_repository aws_ecr_lifecycle_policy)

for dir in envs/qa envs/production modules/yawar-k8s modules/rds modules/edge-api; do
  for type in "${kept[@]}"; do
    check "ephemeral $dir declares no $type" lacks "$type" "$tf/$dir"
  done
done

for env in qa production; do
  for type in "${kept[@]}"; do
    check "persistent envs/$env-persistent declares $type" declares "$type" "$tf/envs/$env-persistent"
  done
  check "envs/$env-persistent refuses to destroy what it owns" grep -q 'prevent_destroy = true' "$tf/envs/$env-persistent/main.tf"
  for type in "${kept[@]}"; do
    check "envs/$env forgets module.cluster.$type.this without destroying it" forgets "module.cluster.$type.this" "$tf/envs/$env/removed.tf"
  done
  check "envs/$env: no removed block destroys" never_destroys "$tf/envs/$env/removed.tf"
done

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
