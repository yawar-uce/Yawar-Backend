#!/usr/bin/env bash
# Tests of make db-backup and make db-restore (YAW-245): a real PostgreSQL 16 in Docker plays the cluster; aws and kubectl are fakes that
# run the node script here and keep the "bucket" and the "parameters" in a temporary directory.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
export FAKE=$work PG_CONTAINER=yawar-db-test-$$
trap 'docker rm -f "$PG_CONTAINER" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
mkdir -p "$work/bin" "$work/s3" "$work/ssm" "$work/out"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }

cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
[ "$1" = -n ] && shift 2
case "$1 $2" in
  "exec -i")
    if [ "$3" = n8n-0 ]; then cat >"$FAKE/n8n-imported"; exit 0; fi
    while [ "$1" != -- ]; do shift; done
    shift
    exec docker exec -i "$PG_CONTAINER" "$@" ;;
  "exec n8n-0") echo '[{"name":"demo workflow"}]' ;;
  "get pod") echo pod/n8n-0 ;;
  "get secret")
    case "$*" in *ms-donors-secrets*) printf yes ;; *USERNAME*) printf admin ;; *) printf 'keycloak-admin-secret' ;; esac ;;
  "get deployment") printf 1 ;;
  # The Job of the last deployment, as the cluster returns it: with what only a finished Job has.
  "get job")
    [ -n "${NO_REALM_JOB:-}" ] || cat <<'JSON'
{"apiVersion":"batch/v1","kind":"Job","metadata":{"name":"keycloak-config","uid":"11111111-aaaa","resourceVersion":"42",
"labels":{"app.kubernetes.io/name":"keycloak-config","batch.kubernetes.io/controller-uid":"11111111-aaaa","controller-uid":"11111111-aaaa"}},
"spec":{"backoffLimit":4,"selector":{"matchLabels":{"batch.kubernetes.io/controller-uid":"11111111-aaaa"}},
"template":{"metadata":{"labels":{"app.kubernetes.io/name":"keycloak-config","job-name":"keycloak-config","batch.kubernetes.io/job-name":"keycloak-config",
"batch.kubernetes.io/controller-uid":"11111111-aaaa","controller-uid":"11111111-aaaa"}},
"spec":{"restartPolicy":"OnFailure","containers":[{"name":"keycloak-config","image":"keycloak-config-cli:test",
"env":[{"name":"KC_AD_BIND_PASSWORD","valueFrom":{"secretKeyRef":{"name":"samba-ad-secrets","key":"SVC_KEYCLOAK"}}}]}]}}},
"status":{"succeeded":1,"conditions":[{"type":"Complete","status":"True"}]}}
JSON
    ;;
  "replace --force") cat "${*: -1}" >"$FAKE/realm-job"; echo "replace job" >>"$FAKE/actions" ;;
  "wait --for=condition=complete") echo "wait $3" >>"$FAKE/actions"; [ -z "${REALM_JOB_FAILS:-}" ] ;;
  "scale deployment") echo "scale $3 $4" >>"$FAKE/actions" ;;
  "rollout status" | "rollout restart") echo "rollout $2 $3" >>"$FAKE/actions" ;;
  "patch secret") cat "${*: -1}" >"$FAKE/patched" ;;
  "logs deployment/ms-donors") cat "$FAKE/donors-log" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
EOF

cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
arg() { local want=$1; shift; while [ $# -gt 1 ]; do [ "$1" = "$want" ] && { echo "$2"; return; }; shift; done; }
object() { echo "$FAKE/s3/${1#s3://*/}"; }
case "$1 $2" in
  "sts get-caller-identity") echo 123456789012 ;;
  "ec2 describe-instances") echo i-0123456789abcdef0 ;;
  "ssm describe-instance-information") echo Online ;;
  "ssm put-parameter")
    file=$(arg --cli-input-json "$@")
    python3 -I -c 'import json, sys; sys.stdout.write(json.load(open(sys.argv[1]))["Value"])' "${file#file://}" >"$FAKE/ssm/value" ;;
  "ssm get-parameter") cat "$FAKE/ssm/value" ;;
  "ssm delete-parameter") rm -f "$FAKE/ssm/value" ;;
  "ssm send-command")
    file=$(arg --parameters "$@")
    python3 -I -c 'import json, sys; print("\n".join(json.load(open(sys.argv[1]))["commands"]))' "${file#file://}" >"$FAKE/commands"
    if sh "$FAKE/commands" >"$FAKE/stdout" 2>"$FAKE/stderr"; then echo Success; else echo Failed; fi >"$FAKE/status"
    echo command-1 ;;
  "ssm get-command-invocation")
    case $(arg --query "$@") in
      Status) cat "$FAKE/status" ;;
      StandardOutputContent) cat "$FAKE/stdout" ;;
      StandardErrorContent) cat "$FAKE/stderr" ;;
    esac ;;
  "s3 cp")
    shift 2
    [ "$1" = --only-show-errors ] && shift
    case $1 in
      s3://*) cp "$(object "$1")" "$2" ;;
      *) mkdir -p "$(dirname "$(object "$2")")" && cp "$1" "$(object "$2")" ;;
    esac ;;
  "s3 presign") echo "file://$(object "$3")" ;;
  "s3api list-object-versions")
    if [ -f "$FAKE/s3/$(arg --prefix "$@")" ]; then echo v1; else echo None; fi ;;
  "s3api delete-object") rm -f "$FAKE/s3/$(arg --key "$@")" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
EOF
cat >"$work/bin/gh" <<'EOF'
#!/usr/bin/env bash
cat "$FAKE/secret-names"
EOF
chmod +x "$work/bin/kubectl" "$work/bin/aws" "$work/bin/gh"

# Docker Hub answers 504 to the token request of a runner now and then: the image is pulled with retries.
"$root/.github/scripts/retry.sh" 5 15 docker pull --quiet postgres:16-alpine >/dev/null
docker run -d --name "$PG_CONTAINER" -e POSTGRES_USER=yawar_admin -e POSTGRES_PASSWORD="$(openssl rand -hex 12)" \
  postgres:16-alpine >/dev/null
for _ in $(seq 1 60); do
  docker exec "$PG_CONTAINER" pg_isready -q -h 127.0.0.1 -U yawar_admin && break
  sleep 1
done
sql() { docker exec -i "$PG_CONTAINER" psql -q -v ON_ERROR_STOP=1 -U yawar_admin -d "$1" -tA; }
sql postgres <<'SQL'
create role donors_app login;
create role keycloak login;
create database donors_db owner donors_app;
create database keycloak owner keycloak;
SQL
sql donors_db <<'SQL'
create table donor (id int primary key, blood_type bytea);
insert into donor values (1, '\x0102'), (2, null), (3, '\x0304');
SQL
echo "create table user_entity (id int, username text); insert into user_entity values (1, 'secret-username');" | sql keycloak

passphrase="test-passphrase-$(openssl rand -hex 6)"
backup() { # [extra env]
  env BACKUP_PASSPHRASE="$passphrase" BACKUP_DIR="$work/out" ENV=qa SRC_DIR="$root" POLL_S=0 PATH="$work/bin:$PATH" \
    "$@" "$root/.github/scripts/db-backup.sh" >"$work/log" 2>&1
}

check "make db-backup succeeds" backup
file=$(find "$work/out" -name 'qa-*.tar.gpg')
check "... saves one file named after the environment and the time" test -f "$file"
check "... with its SHA-256" bash -c 'cd "$1" && sha256sum --quiet -c ./*.sha256' _ "$work/out"
check "... prints no data" lacks secret-username "$work/log"
check "... nor the passphrase" lacks "$passphrase" "$work/log"
check "... nor the Keycloak password" lacks keycloak-admin-secret "$work/log"
check "... keeps the passphrase out of the SSM command" lacks "$passphrase" "$work/commands"
check "... and the file is encrypted" bash -c '! grep -qa -e secret-username -e keycloak-admin-secret "$1"' _ "$file"
check "... leaves nothing in the bucket" bash -c '[ -z "$(find "$1" -type f)" ]' _ "$work/s3"
check "... nor in the parameter store" test ! -e "$work/ssm/value"
check "... and reports the rows of each database" contains "database donors_db: 1 tables, 3 rows" "$work/log"

mkdir -p "$work/opened" "$work/gnupg" && chmod 700 "$work/gnupg"
GNUPGHOME=$work/gnupg gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$file" 3<<<"$passphrase" |
  tar -C "$work/opened" -xf -
check "the archive holds both databases" bash -c 'test -s "$1/db/donors_db.dump" && test -s "$1/db/keycloak.dump"' _ "$work/opened"
check "... the rows of each table" grep -qP 'donors_db\tpublic.donor\t3' "$work/opened/rows.tsv"
check "... the n8n workflows" contains "demo workflow" "$work/opened/n8n-workflows.json"
check "... and the Keycloak administrator" contains keycloak-admin-secret "$work/opened/keycloak-admin-password"
echo "create database restored;" | sql postgres
docker exec -i "$PG_CONTAINER" pg_restore -U yawar_admin -d restored <"$work/opened/db/donors_db.dump"
check "the dump restores with its rows" test "$(echo 'select count(*) from donor' | sql restored)" = 3

check "a short passphrase is refused" bash -c '! "$@" >/dev/null 2>&1' _ env BACKUP_PASSPHRASE=short ENV=qa PATH="$work/bin:$PATH" "$root/.github/scripts/db-backup.sh"
check "an unknown environment is refused" bash -c '! "$@" >/dev/null 2>&1' _ env ENV=dev "$root/.github/scripts/db-backup.sh"

# --- restore, into an environment whose databases hold something else (a new account).
sql donors_db <<'SQL'
delete from donor where id <> 1;
create table newer_migration (id int);
SQL
sql keycloak <<'SQL'
delete from user_entity;
SQL
echo DONORS_BLOOD_TYPE_KEY >"$work/secret-names"
echo '{"message":"blood type key check: 2 stored values readable"}' >"$work/donors-log"
restore() { # [VAR=value...]
  rm -f "$work/actions" "$work/patched" "$work/n8n-imported" "$work/realm-job"
  env BACKUP_PASSPHRASE="$passphrase" ENV=qa FILE="$file" CONFIRM=qa SRC_DIR="$root" POLL_S=0 CHECK_ATTEMPTS=1 \
    PATH="$work/bin:$PATH" "$@" "$root/.github/scripts/db-restore.sh" >"$work/log" 2>&1
}
refused() { ! restore "$@"; }
donors() { echo 'select count(*) from donor' | sql donors_db; }

check "restore is refused without CONFIRM of the environment" refused CONFIRM=production
: >"$work/secret-names"
check "... without DONORS_BLOOD_TYPE_KEY in GitHub" refused
echo DONORS_BLOOD_TYPE_KEY >"$work/secret-names"
check "... with a wrong passphrase" refused BACKUP_PASSPHRASE=another-passphrase-123
check "... which says why" contains "wrong passphrase" "$work/log"
cp "$file" "$work/damaged" && cp "$file.sha256" "$work/damaged.sha256" && echo x >>"$work/damaged"
check "... or with a damaged file" refused FILE="$work/damaged"
check "... and nothing changed" test "$(donors)" = 1

check "make db-restore succeeds" restore
check "... brings the rows back" test "$(donors)" = 3
check "... removes what the backup did not have" test "$(echo "select to_regclass('newer_migration') is null" | sql donors_db)" = t
check "... leaves the tables to the owner of the database" test \
  "$(echo "select tableowner from pg_tables where tablename = 'donor'" | sql donors_db)" = donors_app
check "... restores Keycloak" test "$(echo 'select username from user_entity' | sql keycloak)" = secret-username
check "... stops the writers and starts them again" bash -c \
  'grep -q "scale ms-donors --replicas=0" "$1" && grep -q "scale keycloak --replicas=1" "$1"' _ "$work/actions"
check "... puts the Keycloak password of the backup in the Secret" contains keycloak-admin-secret "$work/patched"
# YAW-355: the restored realm carries the bind password of the directory (and the client secrets) of the backup; the Job
# of the deployment applies the realm again with the Secrets of this cluster.
check "... applies the realm again with the Secrets of this cluster" contains '"secretKeyRef"' "$work/realm-job"
check "... once Keycloak runs with the restored database" bash -c \
  '[ "$(grep -n "rollout status deployment/keycloak" "$1" | cut -d: -f1)" -lt "$(grep -n "replace job" "$1" | cut -d: -f1)" ]' _ "$work/actions"
check "... and waits for it" contains "wait job/keycloak-config" "$work/actions"
check "... as a new Job: nothing of the finished one" bash -c '! grep -q -e controller-uid -e resourceVersion -e succeeded -e matchLabels -e job-name "$1"' _ "$work/realm-job"
check "... and says so" contains "realm applied again" "$work/log"
check "... imports the n8n workflows" contains "demo workflow" "$work/n8n-imported"
check "... reports the blood type key check" contains "2 stored values readable" "$work/log"
check "... prints no data nor secrets" bash -c '! grep -q -e secret-username -e keycloak-admin-secret -e "$2" "$1"' _ "$work/log" "$passphrase"
check "... leaves nothing in the bucket" bash -c '[ -z "$(find "$1" -type f)" ]' _ "$work/s3"
check "running it again is safe" restore
check "a realm that cannot be applied again fails the restore" refused REALM_JOB_FAILS=1
check "... saying where to look" contains "keycloak-config" "$work/log"
check "a cluster without the Job of the realm restores, with a warning" restore NO_REALM_JOB=1
check "... that says what to do" contains "deploy the environment again" "$work/log"
echo 'blood type key check FAILED: 2 of 2 stored values unreadable' >"$work/donors-log"
check "a key that cannot read the blood types fails the restore" refused

if [ "$failures" -ne 0 ]; then
  cat "$work/log"
  echo "$failures test(s) failed"
  exit 1
fi
echo "All backup and restore tests passed."
