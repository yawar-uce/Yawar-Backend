#!/usr/bin/env bash
# Tests of the DB_MODE switch of deploy/aws/node-lib.sh (ADR-050): where make db-backup and make db-restore run psql,
# pg_dump and pg_restore, how the master login is refreshed from Secrets Manager or SSM before each run, which image the
# tools Pod gets, and what the restore prompt shows. kubectl and aws are fakes that record their arguments and standard
# input; no cluster, no Docker, no AWS.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
failures=0
password=Rotation-test-A1 # a made-up value; the checks prove that it is only ever written to the Secret manifest
password2=Rotation-test-B2

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }
before() { # <first> <second> <file>: the first text appears on an earlier line than the second
  local a b
  a=$(grep -nF -- "$1" "$3" | head -1 | cut -d: -f1)
  b=$(grep -nF -- "$2" "$3" | head -1 | cut -d: -f1)
  [ -n "$a" ] && [ -n "$b" ] && [ "$a" -lt "$b" ]
}
b64() { printf '%s' "$1" | base64 | tr -d '\n'; }

cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
echo "ARGS $*" >>"$FAKE/calls"
case " $* " in
  *" create -f - "* | *" replace -f - "*)
    data=$(cat)
    case $data in
      *"kind: Pod"*) printf '%s\n' "$data" >>"$FAKE/manifest.pod" ;;
      *"kind: Secret"*) printf '%s\n' "$data" >>"$FAKE/manifest.secret" ;;
    esac ;;
  *" get secret rds-master "*) [ -z "${FAKE_SECRET_EXISTS:-}" ] || echo secret/rds-master ;;
  *"get service postgres"*"engine-major"*) printf '%s' "${FAKE_MAJOR-16}" ;;
esac
EOF
cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
echo "AWS $*" >>"$FAKE/aws.calls"
case "$1 $2" in
  "rds describe-db-instances")
    case "$*" in
      *MasterUserSecret*) printf '%s' "${FAKE_ARN-arn:aws:secretsmanager:us-east-1:123456789012:secret:rds-db-abc}" ;;
      *MasterUsername*) printf yawar_admin ;;
      *Endpoint.Address*) printf '%s' "${FAKE_ENDPOINT-yawar-qa-postgres.abc.us-east-1.rds.amazonaws.com}" ;;
    esac ;;
  "secretsmanager get-secret-value") printf '{"username":"yawar_admin","password":"%s"}' "$FAKE_PASSWORD" ;;
  "ssm get-parameter") printf '%s' "$FAKE_PASSWORD" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/kubectl" "$work/bin/aws"

fresh() { rm -f "$work"/calls "$work"/aws.calls "$work"/manifest.pod "$work"/manifest.secret; touch "$work/calls" "$work/aws.calls"; }

# run <log> <DB_MODE> [NAME=value ...]: starts the tools, runs one command, stops the tools
run() {
  local log=$1 mode=$2
  shift 2
  env -i HOME="$work" PATH="$work/bin:$PATH" FAKE="$work" FAKE_PASSWORD="$password" ENVIRONMENT=qa DB_MODE="$mode" "$@" bash -c '
    set -euo pipefail # like the node scripts
    . "$1/deploy/aws/node-lib.sh"
    db_tools_start
    pg_exec "pg_dump -U \"\$POSTGRES_USER\" -Fc donors_db"
    db_tools_stop' _ "$root" >"$log" 2>&1
}
failing() { ! run "$@"; }

# ---- rds mode, nothing given: the node asks RDS for the master secret ----
fresh
check "rds mode runs" run "$work/rds.log" rds
cp "$work/calls" "$work/rds.calls"
cp "$work/manifest.pod" "$work/rds.pod"
cp "$work/manifest.secret" "$work/rds.secret"
cp "$work/aws.calls" "$work/rds.aws"
check "rds: a tools Pod is created from a manifest on stdin" contains "ARGS -n yawar-qa create -f -" "$work/rds.calls"
check "rds: it waits for the Pod" contains "wait --for=condition=Ready pod/yawar-db-tools" "$work/rds.calls"
check "rds: the command runs in the tools Pod, not in postgres-0" contains "exec -i yawar-db-tools -- sh -c" "$work/rds.calls"
check "rds: postgres-0 is never used" lacks "postgres-0" "$work/rds.calls"
check "rds: the Pod is deleted at the end" contains "delete pod yawar-db-tools --ignore-not-found --wait=false" "$work/rds.calls"
check "rds: the master login comes from the Secret rds-master" contains "name: rds-master" "$work/rds.pod"
check "rds: TLS is required" contains "PGSSLMODE" "$work/rds.pod"
check "rds: no password value in the Pod manifest" lacks "password:" "$work/rds.pod"
check "rds: the image is postgres:<major>-alpine from the Service annotation" contains "image: postgres:16-alpine" "$work/rds.pod"
check "rds: the annotation is read from the Service postgres" contains "get service postgres" "$work/rds.calls"

check "refresh: RDS is asked for the instance of the environment" contains "describe-db-instances --db-instance-identifier yawar-qa-postgres" "$work/rds.aws"
check "refresh: the secret of Secrets Manager is read" contains "secretsmanager get-secret-value --secret-id arn:aws:secretsmanager:us-east-1:123456789012:secret:rds-db-abc" "$work/rds.aws"
check "refresh: the Secret rds-master is created (it did not exist)" contains "ARGS -n yawar-qa create -f -" "$work/rds.calls"
check "refresh: the manifest holds the user" contains "username: \"$(b64 yawar_admin)\"" "$work/rds.secret"
check "refresh: the manifest holds the password, base64" contains "password: \"$(b64 "$password")\"" "$work/rds.secret"
check "refresh: the password is in no kubectl argument" lacks "$password" "$work/rds.calls"
check "refresh: the password is in no aws argument" lacks "$password" "$work/rds.aws"
check "refresh: the password is not printed" lacks "$password" "$work/rds.log"
check "refresh: the Secret is refreshed before the Pod is created" before "get secret rds-master" "wait --for=condition=Ready" "$work/rds.calls"

# ---- a rotated password replaces the Secret ----
fresh
check "a rotated password: the run works" run "$work/rot.log" rds FAKE_PASSWORD="$password2" FAKE_SECRET_EXISTS=1
check "a rotated password: the existing Secret is replaced, not created" contains "ARGS -n yawar-qa replace -f -" "$work/calls"
check "a rotated password: the new value is in the manifest" contains "password: \"$(b64 "$password2")\"" "$work/manifest.secret"
check "a rotated password: the old value is not" lacks "$(b64 "$password")" "$work/manifest.secret"

# ---- explicit variables of a deployment: no question to RDS ----
fresh
check "explicit ARN: the run works" run "$work/arn.log" rds RDS_MASTER_SECRET_ARN=arn:aws:secretsmanager:us-east-1:123456789012:secret:given-xyz
check "explicit ARN: RDS is not asked" lacks "describe-db-instances" "$work/aws.calls"
check "explicit ARN: that secret is read" contains "--secret-id arn:aws:secretsmanager:us-east-1:123456789012:secret:given-xyz" "$work/aws.calls"

# ---- fallback: the instance has no managed secret, the password is in SSM ----
fresh
check "ssm fallback: the run works" run "$work/ssm.log" rds FAKE_ARN=None
check "ssm fallback: the parameter of the environment is read" contains "ssm get-parameter --name /yawar/qa/rds/master-password --with-decryption" "$work/aws.calls"
check "ssm fallback: the user comes from the instance" contains "username: \"$(b64 yawar_admin)\"" "$work/manifest.secret"
check "ssm fallback: no Secrets Manager call" lacks "secretsmanager" "$work/aws.calls"
fresh
check "ssm given without the user is refused" failing "$work/ssm-nouser.log" rds RDS_MASTER_PASSWORD_PARAMETER=/yawar/qa/rds/master-password
fresh
check "ssm given with the user works" run "$work/ssm-user.log" rds RDS_MASTER_PASSWORD_PARAMETER=/yawar/qa/rds/master-password RDS_MASTER_USERNAME=yawar_admin

# ---- the tools image ----
fresh
check "image: another major version follows the Service annotation" run "$work/v17.log" rds FAKE_MAJOR=17
check "image: postgres:17-alpine" contains "image: postgres:17-alpine" "$work/manifest.pod"
fresh
check "image: DB_TOOLS_IMAGE overrides it" run "$work/override.log" rds FAKE_MAJOR= DB_TOOLS_IMAGE=registry.example/postgres:16-test
check "image: the override is used" contains "image: registry.example/postgres:16-test" "$work/manifest.pod"
fresh
check "image: a release without the annotation is refused" failing "$work/noannotation.log" rds FAKE_MAJOR=
check "image: the message says the chart is not in RDS mode" contains "not deployed in RDS mode" "$work/noannotation.log"
check "image: nothing was created" lacks "create -f -" "$work/calls"

# ---- in-cluster mode is unchanged ----
fresh
check "in-cluster mode runs" run "$work/in.log" in-cluster
check "in-cluster: the command runs in postgres-0" contains "exec -i postgres-0 -c postgres -- sh -c" "$work/calls"
check "in-cluster: no tools Pod is created or deleted" lacks "yawar-db-tools" "$work/calls"
check "in-cluster: no AWS call and no Secret" bash -c '[ ! -s "$1/aws.calls" ] && ! grep -q "secret" "$1/calls"' _ "$work"

check "an unknown mode is refused" bash -c '! FAKE=$1 PATH="$1/bin:$PATH" ENVIRONMENT=qa DB_MODE=bogus bash -c ". \"$2/deploy/aws/node-lib.sh\"; pg_exec true" >/dev/null 2>&1' _ "$work" "$root"
check "n8n is a StatefulSet, the services are Deployments" bash -c '
  ENVIRONMENT=qa bash -c ". \"$1/deploy/aws/node-lib.sh\"; [ \"\$(workload_kind n8n)\" = statefulset ] && [ \"\$(workload_kind ms-donors)\" = deployment ]"' _ "$root"

# ---- the restore prompt shows the mode and the host (db-common.sh, laptop side) ----
host() { # <DB_MODE> [NAME=value ...]
  local mode=$1
  shift
  env -i HOME="$work" PATH="$work/bin:$PATH" FAKE="$work" "$@" bash -c '. "$1/.github/scripts/db-common.sh"; env=qa DB_MODE=$2; db_target_host' _ "$root" "$mode"
}
check "restore prompt: rds mode shows the endpoint" bash -c '[ "$(cat "$1")" = yawar-qa-postgres.abc.us-east-1.rds.amazonaws.com ]' _ <(host rds)
check "restore prompt: an unreadable endpoint is shown as unknown" bash -c 'grep -q "^unknown" "$1"' _ <(host rds FAKE_ENDPOINT=)
check "restore prompt: in-cluster mode shows postgres-0 and the namespace" bash -c '[ "$(cat "$1")" = "postgres-0 in namespace yawar-qa" ]' _ <(host in-cluster)
check "restore: the target line has the mode and the host" grep -qF 'target="$env, DB_MODE=$DB_MODE, host $(db_target_host)"' "$root/.github/scripts/db-restore.sh"
check "restore: the confirmation question shows the target" grep -qF 'REPLACES the databases of $target' "$root/.github/scripts/db-restore.sh"

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
