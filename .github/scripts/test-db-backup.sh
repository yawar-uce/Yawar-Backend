#!/usr/bin/env bash
# Tests of make db-backup (YAW-245): a real PostgreSQL 16 in Docker plays the cluster; aws and kubectl are fakes that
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
    while [ "$1" != -- ]; do shift; done
    shift
    exec docker exec -i "$PG_CONTAINER" "$@" ;;
  "exec n8n-0") echo '[{"name":"demo workflow"}]' ;;
  "get pod") echo pod/n8n-0 ;;
  "get secret")
    case "$*" in *USERNAME*) printf admin ;; *) printf 'keycloak-admin-secret' ;; esac ;;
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
    mkdir -p "$(dirname "$(object "$2")")"
    cp "$1" "$(object "$2")" ;;
  "s3 presign") echo "file://$(object "$3")" ;;
  "s3api list-object-versions")
    if [ -f "$FAKE/s3/$(arg --prefix "$@")" ]; then echo v1; else echo None; fi ;;
  "s3api delete-object") rm -f "$FAKE/s3/$(arg --key "$@")" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/kubectl" "$work/bin/aws"

docker run -d --name "$PG_CONTAINER" -e POSTGRES_USER=yawar_admin -e POSTGRES_PASSWORD="$(openssl rand -hex 12)" \
  postgres:16-alpine >/dev/null
for _ in $(seq 1 60); do
  docker exec "$PG_CONTAINER" pg_isready -q -h 127.0.0.1 -U yawar_admin && break
  sleep 1
done
sql() { docker exec -i "$PG_CONTAINER" psql -q -v ON_ERROR_STOP=1 -U yawar_admin -d "$1" -tA; }
echo "create database donors_db; create database keycloak;" | sql postgres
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

if [ "$failures" -ne 0 ]; then
  cat "$work/log"
  echo "$failures test(s) failed"
  exit 1
fi
echo "All backup tests passed."
