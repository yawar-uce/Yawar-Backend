#!/usr/bin/env bash
# Tests of the two Terraform states of each environment (YAW-350): the ephemeral root (envs/<env> and the modules it
# calls) is destroyed between lab sessions, so it must own nothing that has to survive; the persistent root
# (envs/<env>-persistent) owns it. Reads the *.tf files; with terraform installed it also runs the mocked tests of the
# ephemeral roots and looks at their state (no AWS). REQUIRE_TERRAFORM=1 (make tf-check): a missing terraform fails.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
tf=$root/infra/terraform
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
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

sets() { grep -qE "^[[:space:]]*$1[[:space:]]*=[[:space:]]*$2([[:space:]]|\$)" "$3"; }
unset_in() { ! grep -qE "^[[:space:]]*$1[[:space:]]*=" "$2"; }

kept=(aws_eip aws_ecr_repository aws_ecr_lifecycle_policy)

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
  for address in aws_eip.this aws_ecr_repository.this aws_ecr_lifecycle_policy.this; do
    check "envs/$env forgets module.cluster.$address without destroying it" forgets "module.cluster.$address" "$tf/envs/$env/removed.tf"
  done
  check "envs/$env: no removed block destroys" never_destroys "$tf/envs/$env/removed.tf"
done
check "envs/production forgets the Elastic IP of the second load balancer zone" forgets module.cluster.aws_eip.lb_extra "$tf/envs/production/removed.tf"

check "the bastion of production takes the Elastic IP of the persistent root" sets bastion_elastic_ip true "$tf/envs/production/main.tf"
check "the bastion of qa has no Elastic IP" unset_in bastion_elastic_ip "$tf/envs/qa/main.tf"

# What "terraform destroy" would act on is what the state holds. The mocked tests apply the whole root; -verbose prints
# the state of every run as "# <address>:". A managed aws_eip there would be released by a destroy.
managed_eip='^# (module\.[a-z0-9_]+\.)*aws_eip\.'
read_eip='^# (module\.[a-z0-9_]+\.)*data\.aws_eip\.'
no_managed_eip() { ! grep -qE "$managed_eip" "$1"; }
reads_eip() { grep -qE "$read_eip" "$1"; }
if command -v terraform >/dev/null; then
  for env in qa production; do
    state=$work/$env.state
    passed=true
    {
      terraform -chdir="$tf/envs/$env" init -backend=false -input=false &&
        terraform -chdir="$tf/envs/$env" test -no-color -verbose
    } >"$state" 2>&1 || passed=false
    check "envs/$env: its mocked tests pass" "$passed"
    check "envs/$env reads the Elastic IPs (data sources in its state)" reads_eip "$state"
    check "destroying envs/$env plans no change to any aws_eip: its state holds none" no_managed_eip "$state"
  done
elif [ "${REQUIRE_TERRAFORM:-}" = 1 ]; then
  check "terraform is installed (REQUIRE_TERRAFORM=1)" false
else
  echo "skip the state of the ephemeral roots: terraform is not installed here (make tf-check runs it)"
fi

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
