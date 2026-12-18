#!/usr/bin/env bash
# Tests of rds_deploy_guard in deploy/aws/node-lib.sh (ADR-050): RDS mode is sticky, and an RDS endpoint needs a master
# login. kubectl is a fake that answers the two questions the guard asks; no cluster, no Docker, no AWS.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }

# Service postgres: FAKE_TYPE (empty = no such Service) and FAKE_HOST.
cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
echo "ARGS $*" >>"$FAKE/calls"
case "$*" in
  *"get service postgres"*"spec.type"*) printf '%s' "${FAKE_TYPE:-}" ;;
  *"get service postgres"*"spec.externalName"*) printf '%s' "${FAKE_HOST:-}" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/kubectl"

# guard <log> [NAME=value ...]: runs rds_deploy_guard with a clean environment plus the given variables
guard() {
  local log=$1
  shift
  env -i HOME="$work" PATH="$work/bin:$PATH" FAKE="$work" ENVIRONMENT=qa "$@" bash -c '
    . "$1/deploy/aws/node-lib.sh"
    rds_deploy_guard' _ "$root" >"$log" 2>&1
}
refused() { ! guard "$@"; }

: >"$work/calls"
check "a fresh namespace without RDS deploys as before" guard "$work/fresh.log"
check "an in-cluster release (ClusterIP) deploys as before" guard "$work/cluster.log" FAKE_TYPE=ClusterIP

check "an RDS release without RDS_ADDRESS is refused" refused "$work/sticky.log" FAKE_TYPE=ExternalName FAKE_HOST=db.example.internal
check "the refusal names the namespace and the endpoint" contains "qa already runs on RDS (Service postgres is an ExternalName to db.example.internal)" "$work/sticky.log"
check "the refusal explains both ways out" contains "RDS_ALLOW_LEAVE_RDS=yes" "$work/sticky.log"
check "the refusal says what would happen" contains "in-cluster PostgreSQL on an empty volume" "$work/sticky.log"
check "an RDS release with the explicit override deploys" guard "$work/override.log" FAKE_TYPE=ExternalName FAKE_HOST=db.example.internal RDS_ALLOW_LEAVE_RDS=yes
check "any other override value does not count" refused "$work/override-bad.log" FAKE_TYPE=ExternalName FAKE_HOST=db.example.internal RDS_ALLOW_LEAVE_RDS=true
check "an RDS release with RDS_ADDRESS and a master secret deploys" guard "$work/ok.log" FAKE_TYPE=ExternalName FAKE_HOST=db.example.internal \
  RDS_ADDRESS=db.example.internal RDS_MASTER_SECRET_ARN=arn:aws:secretsmanager:us-east-1:123456789012:secret:rds-abc

check "RDS_ADDRESS without any master login is refused" refused "$work/nomaster.log" RDS_ADDRESS=db.example.internal
check "the message names both variables" contains "neither RDS_MASTER_SECRET_ARN nor RDS_MASTER_PASSWORD_PARAMETER" "$work/nomaster.log"
check "RDS_ADDRESS with the Secrets Manager ARN deploys" guard "$work/arn.log" RDS_ADDRESS=db.example.internal \
  RDS_MASTER_SECRET_ARN=arn:aws:secretsmanager:us-east-1:123456789012:secret:rds-abc
check "RDS_ADDRESS with the SSM parameter and the user deploys" guard "$work/ssm.log" RDS_ADDRESS=db.example.internal \
  RDS_MASTER_PASSWORD_PARAMETER=/yawar/qa/rds/master-password RDS_MASTER_USERNAME=yawar_admin
check "the SSM parameter without the user is refused" refused "$work/nouser.log" RDS_ADDRESS=db.example.internal \
  RDS_MASTER_PASSWORD_PARAMETER=/yawar/qa/rds/master-password
check "a master login without RDS_ADDRESS changes nothing" guard "$work/loginonly.log" RDS_MASTER_SECRET_ARN=arn:aws:secretsmanager:us-east-1:123456789012:secret:rds-abc

check "the guard only reads: no create, apply, replace or delete" lacks " create " "$work/calls"
check "the guard never touches Secrets" lacks "secret " "$work/calls"

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
