#!/usr/bin/env bash
# Tests of make db-backup and make db-restore (YAW-245): a real PostgreSQL 16 in Docker plays the cluster; aws and kubectl are fakes that
# run the node script here and keep the "bucket" and the "parameters" in a temporary directory. A real TimescaleDB (the
# image of the chart) plays the pod timescaledb-0 with the cold-chain database: hypertable, compressed chunks and a
# continuous aggregate (YAW-357). The directory (YAW-359) is a folder that plays the data volume of Samba AD: this test
# covers when it is stopped, copied, put back and checked; deploy/ad/backup-restore-test.sh does it with a real Samba AD.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
export FAKE=$work PG_CONTAINER=yawar-db-test-$$ TS_CONTAINER=yawar-ts-test-$$
trap 'docker rm -f "$PG_CONTAINER" "$TS_CONTAINER" >/dev/null 2>&1 || true; rm -rf "$work"' EXIT
mkdir -p "$work/bin" "$work/s3" "$work/ssm" "$work/out" "$work/cluster"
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
    # Keycloak: the admin CLI that removes the users imported from the directory (its last argument is the realm).
    if [ "$3" = deployment/keycloak ]; then echo "remove imported users ${*: -1}" >>"$FAKE/actions"; exit 0; fi
    # The tools Pod on the data volume of the directory ($FAKE/ad-volume). FAIL_DIRECTORY=save|restore: the copy fails.
    if [ "$3" = yawar-ad-tools ]; then
      volume=$FAKE/ad-volume
      case "$*" in
        *ldbsearch*) cat "$volume/accounts.ldif" ;;
        *"-xpf -"*)
          [ "${FAIL_DIRECTORY:-}" != restore ] || { echo "tar: short read" >&2; exit 2; }
          find "$volume" -mindepth 1 ! -path "$volume/tls" ! -path "$volume/tls/*" -delete
          tar -C "$volume" -xf - ;;
        *"-cpf -"*)
          [ "${FAIL_DIRECTORY:-}" != save ] || { echo PARTIAL-COPY; exit 2; }
          tar -C "$volume" --exclude=./tls -cf - . ;;
        *) echo "unexpected in the tools pod: $*" >&2; exit 1 ;;
      esac
      exit
    fi
    # The pod of Samba AD: a bind as the account of Keycloak (password on stdin) and samba-tool user setpassword.
    if [ "$3" = samba-ad-0 ]; then
      case "$*" in
        *ldbsearch*) cat "$FAKE/ad-volume/accounts.ldif" ;; # the accounts of the running directory
        *ldapsearch*) [ "$(cat)" = "$(cat "$FAKE/ad-volume/bind-password")" ] ;;
        *setpassword*) head -n1 | tr -d '\n' >"$FAKE/ad-volume/bind-password"; echo "setpassword ${*: -1}" >>"$FAKE/actions" ;;
        *) echo "unexpected in the directory pod: $*" >&2; exit 1 ;;
      esac
      exit
    fi
    container=$PG_CONTAINER
    if [ "$3" = timescaledb-0 ]; then container=$TS_CONTAINER; fi
    while [ "$1" != -- ]; do shift; done
    shift
    # FAIL_DUMP=postgres|coldchain: pg_dump of that server writes a part of a dump and fails (a stub first in the PATH).
    if { [ "${FAIL_DUMP:-}" = postgres ] && [ "$container" = "$PG_CONTAINER" ]; } ||
      { [ "${FAIL_DUMP:-}" = coldchain ] && [ "$container" = "$TS_CONTAINER" ]; }; then
      exec docker exec -i "$container" sh -c 'PATH=/tmp/yawar-fail:$PATH; export PATH; exec "$@"' sh "$@"
    fi
    exec docker exec -i "$container" "$@" ;;
  "exec n8n-0") echo '[{"name":"demo workflow"}]' ;;
  # NO_COLDCHAIN: an environment deployed without the cold chain (no pod timescaledb-0).
  "get pod")
    if [ "$3" = yawar-ad-tools ]; then echo "0/1 nodes are available: 1 node(s) had untolerated taint"
    elif [ "$3" != timescaledb-0 ]; then [ -n "${NO_N8N:-}" ] || echo pod/n8n-0 # NO_N8N: n8n was stopped for the shutdown
    elif [ -z "${NO_COLDCHAIN:-}" ]; then echo pod/timescaledb-0; fi ;;
  # The Ingress of the chart and the Secret of its certificate (YAW-358); the Secrets of the cluster are files of $FAKE/cluster.
  "get ingress")
    [ -z "${NO_INGRESS:-}" ] || exit 0
    case "$*" in *secretName*) echo yawar-tls ;; *hosts*) echo qa.yawar.example ;; esac ;;
  "get namespace") : ;;
  "get secret")
    case "$*" in
      *yawar-tls*)
        [ -f "$FAKE/cluster/yawar-tls.json" ] || exit 0
        case "$*" in
          *"-o json") cat "$FAKE/cluster/yawar-tls.json" ;; # the whole object; otherwise the jsonpath of tls.crt
          *) python3 -I -c 'import json, sys; sys.stdout.write(json.load(open(sys.argv[1]))["data"]["tls.crt"])' "$FAKE/cluster/yawar-tls.json" ;;
        esac ;;
      *SVC_KEYCLOAK*) printf '%s' "${SVC_SECRET:-cluster-bind-password}" ;;
      *ms-donors-secrets*) printf yes ;;
      *USERNAME*) printf admin ;;
      *) printf 'keycloak-admin-secret' ;;
    esac ;;
  "create -f" | "replace -f")
    name=$(python3 -I -c 'import json, sys; o = json.load(open(sys.argv[1])); print(o["kind"].lower() + " " + o["metadata"]["name"])' "$3")
    echo "$1 $name" >>"$FAKE/actions"
    cp "$3" "$FAKE/cluster/${name#secret }.json" ;;
  "get deployment") printf 1 ;;
  # NO_DIRECTORY: an environment without Samba AD. Its StatefulSet, as far as the tools Pod copies it.
  "get statefulset")
    [ "$3" = samba-ad ] && [ -z "${NO_DIRECTORY:-}" ] || exit 0
    case "$*" in
      *"-o json"*) echo '{"spec":{"template":{"spec":{"containers":[{"name":"samba-ad","image":"registry.test/yawar/samba-ad:abc123"}],"imagePullSecrets":[{"name":"regcred"}],"nodeSelector":{"yawar.io/pool":"platform"},"tolerations":[{"key":"yawar.io/pool","operator":"Exists"}]}}}}' ;;
      *) echo statefulset.apps/samba-ad ;;
    esac ;;
  "scale statefulset") echo "scale $3 $4" >>"$FAKE/actions" ;;
  # FAIL_DIRECTORY=pod: the tools Pod never runs (it cannot be scheduled where the volume is).
  "wait --for=delete" | "wait --for=condition=Ready")
    echo "wait $3" >>"$FAKE/actions"
    [ "${FAIL_DIRECTORY:-}" != pod ] || [ "$3" != pod/yawar-ad-tools ] ;;
  "delete pod") echo "delete pod $3" >>"$FAKE/actions" ;;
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
  # Where the data of the cluster comes from (ConfigMap yawar-data, YAW-364): $FAKE/data-origin.
  "create configmap") printf '%s\n' "$@" ;;
  "apply -f") value=$(sed -n 's/^--from-literal=origin=//p'); if [ -n "$value" ]; then echo "$value" >"$FAKE/data-origin"; fi ;;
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
    # Without a file: the record of the last backup kept in the bucket (a name, no secret).
    if [ -z "$file" ]; then echo "$(arg --name "$@") $(arg --value "$@")" >"$FAKE/backup-record"; exit 0; fi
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
  # What happens to the objects, in order, in $FAKE/s3-actions. CORRUPT_UPLOAD: a backup arrives damaged in the bucket.
  "s3 cp")
    shift 2
    [ "$1" = --only-show-errors ] && shift
    case "$1 $2" in
      "s3://"*" -") echo "read ${1#s3://*/}" >>"$FAKE/s3-actions"; cat "$(object "$1")" ;;
      "- s3://"*) echo "upload ${2#s3://*/}" >>"$FAKE/s3-actions"; mkdir -p "$(dirname "$(object "$2")")" && cat >"$(object "$2")" ;;
      "s3://"*) echo "read ${1#s3://*/}" >>"$FAKE/s3-actions"; cp "$(object "$1")" "$2" ;;
      *)
        echo "upload ${2#s3://*/}" >>"$FAKE/s3-actions"
        mkdir -p "$(dirname "$(object "$2")")" && cp "$1" "$(object "$2")"
        if [ -n "${CORRUPT_UPLOAD:-}" ]; then echo damaged >>"$(object "$2")"; fi ;;
    esac ;;
  "s3 presign") echo "file://$(object "$3")" ;;
  "s3api list-objects-v2")
    prefix=$(arg --prefix "$@")
    keys=$(cd "$FAKE/s3" && { find "$prefix" -type f 2>/dev/null || true; } | LC_ALL=C sort -r | paste -sd '\t' -) # no object: None
    echo "${keys:-None}" ;;
  "s3api list-object-versions")
    if [ -f "$FAKE/s3/$(arg --prefix "$@")" ]; then echo v1; else echo None; fi ;;
  "s3api delete-object") echo "delete $(arg --key "$@")" >>"$FAKE/s3-actions"; rm -f "$FAKE/s3/$(arg --key "$@")" ;;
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
# Keycloak knows a staff account by the object id of the directory (the attribute LDAP_ID of the imported user).
sql keycloak <<'SQL'
create table user_attribute (name text, value text, user_id int, id text);
insert into user_attribute values ('LDAP_ID', '11111111-1111-1111-1111-111111111111', 1, 'a1'), ('locale', 'es', 1, 'a2');
SQL

# The cold-chain database, as ms-cold-chain makes it: a hypertable with compressed chunks and a continuous aggregate.
ts_image=$(sed -n 's/^  image: \(timescale\/timescaledb:[^ ]*\).*/\1/p' "$root/deploy/helm/yawar/values.yaml")
"$root/.github/scripts/retry.sh" 5 15 docker pull --quiet "$ts_image" >/dev/null
docker run -d --name "$TS_CONTAINER" -e POSTGRES_USER=postgres -e POSTGRES_PASSWORD="$(openssl rand -hex 12)" \
  -e POSTGRES_DB=coldchain_db -e TS_TUNE_MEMORY=384MB -e TS_TUNE_NUM_CPUS=1 "$ts_image" >/dev/null
# Over TCP, as the probe of the chart: the temporary server of the first start does not listen there.
for _ in $(seq 1 90); do
  docker exec "$TS_CONTAINER" pg_isready -q -h 127.0.0.1 -U postgres -d coldchain_db && break
  sleep 1
done
ts_sql() { docker exec -i "$TS_CONTAINER" psql -q -v ON_ERROR_STOP=1 -U "${TS_USER:-coldchain_app}" -d coldchain_db -tA; }
TS_USER=postgres ts_sql <<'SQL'
create role coldchain_app login;
alter database coldchain_db owner to coldchain_app;
alter schema public owner to coldchain_app;
SQL
ts_sql >/dev/null <<'SQL'
set client_min_messages = error; -- so few rows compress badly, and TimescaleDB says so
create table fridge (id text primary key, name text);
insert into fridge values ('f1', 'secret-fridge'), ('f2', 'other');
create table reading (ts timestamptz not null, sensor_id text not null, temp double precision);
select create_hypertable('reading', by_range('ts', interval '1 day'));
alter table reading set (timescaledb.compress, timescaledb.compress_segmentby = 'sensor_id', timescaledb.compress_orderby = 'ts DESC');
insert into reading select t, 'f1', 4.0 from generate_series(now() - interval '5 days', now(), interval '15 minutes') t;
select compress_chunk(c) from show_chunks('reading', older_than => interval '3 days') c;
create materialized view reading_5min with (timescaledb.continuous) as
  select time_bucket('5 minutes', ts) as bucket, sensor_id, avg(temp) as temp from reading group by 1, 2 with no data;
call refresh_continuous_aggregate('reading_5min', null, null);
SQL
readings() { echo 'select count(*) from reading' | ts_sql; }

# The certificate of the public host, as cert-manager keeps it: a Secret with its annotations and labels, and with what
# only a live object has. tls_secret <file> <host> <days left>
tls_secret() {
  openssl req -x509 -newkey rsa:2048 -nodes -days "$3" -subj "/CN=$2" -addext "subjectAltName=DNS:$2" \
    -keyout "$work/tls.key" -out "$work/tls.crt" 2>/dev/null
  python3 -I -c 'import base64, json, sys
b64 = lambda path: base64.b64encode(open(path, "rb").read()).decode()
json.dump({"apiVersion": "v1", "kind": "Secret", "type": "kubernetes.io/tls",
           "metadata": {"name": "yawar-tls", "namespace": "yawar-qa", "uid": "22222222-bbbb", "resourceVersion": "4711",
                        "creationTimestamp": "2026-12-01T00:00:00Z", "managedFields": [{"manager": "cert-manager-certificates-issuing"}],
                        "labels": {"controller.cert-manager.io/fao": "true"},
                        "annotations": {"cert-manager.io/issuer-name": "letsencrypt-prod", "cert-manager.io/issuer-kind": "ClusterIssuer",
                                        "cert-manager.io/issuer-group": "cert-manager.io", "cert-manager.io/certificate-name": "yawar-tls",
                                        "cert-manager.io/alt-names": sys.argv[4], "cert-manager.io/common-name": sys.argv[4],
                                        "kubectl.kubernetes.io/last-applied-configuration": "{}"}},
           "data": {"tls.crt": b64(sys.argv[2]), "tls.key": b64(sys.argv[3])}}, open(sys.argv[1], "w"))' "$1" "$work/tls.crt" "$work/tls.key" "$2"
}
tls_field() { python3 -I -c 'import json, sys
o = json.load(open(sys.argv[1]))
for key in sys.argv[2].split("/"):
    o = o[key]
sys.stdout.write(o)' "$1" "$2" 2>/dev/null; } # <file> <path with />
tls_secret "$work/cluster/yawar-tls.json" qa.yawar.example 60
cp "$work/cluster/yawar-tls.json" "$work/tls-at-backup.json"
tls_key_part=$(tls_field "$work/tls-at-backup.json" data/tls.key | cut -c200-260)
# repack <directory> <name>: an archive like the ones of the backup, from an opened and changed one
repack() {
  local gnupg
  gnupg=$(mktemp -d)
  tar -C "$1" -cf - . | GNUPGHOME=$gnupg gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 \
    --symmetric --cipher-algo AES256 --output "$work/$2.tar.gpg" 3<<<"$passphrase"
  rm -rf "$gnupg"
  (cd "$work" && sha256sum "$2.tar.gpg" >"$2.tar.gpg.sha256")
}
for container in "$PG_CONTAINER" "$TS_CONTAINER"; do # the pg_dump that fails, used with FAIL_DUMP
  docker exec "$container" sh -c 'mkdir -p /tmp/yawar-fail && printf "#!/bin/sh\necho PARTIAL-DUMP\nexit 1\n" >/tmp/yawar-fail/pg_dump && chmod 755 /tmp/yawar-fail/pg_dump'
done
readings_at_backup=$(readings)

# The data volume of the directory: its database, the accounts ldbsearch lists (name and object id), the password of the
# bind account of Keycloak, and the mount point of the LDAPS certificate, which belongs to the cluster and not to the copy.
directory() { # <marker of the database> <object id of the first user> <password of the bind account>
  mkdir -p "$work/ad-volume/private" "$work/ad-volume/tls"
  echo "$1" >"$work/ad-volume/private/sam.ldb"
  printf '%s' "$3" >"$work/ad-volume/bind-password"
  cat >"$work/ad-volume/accounts.ldif" <<LDIF
# record 1
dn: CN=yw.recruit01,OU=Personal,OU=Yawar,DC=yawar,DC=lab
sAMAccountName: yw.recruit01
objectGUID: $2

# record 2
dn: CN=svc.keycloak,OU=Servicios,OU=Yawar,DC=yawar,DC=lab
objectGUID: 22222222-2222-2222-2222-222222222222
sAMAccountName: svc.keycloak

# returned 2 records
LDIF
}
directory directory-of-the-backup 11111111-1111-1111-1111-111111111111 bind-password-at-backup
echo certificate-of-this-cluster >"$work/ad-volume/tls/cert.pem"
in_order() { # <action>...: every one is among the actions, each after the one before
  local last=0 line action
  for action in "$@"; do
    line=$(grep -n -- "$action" "$work/actions" 2>/dev/null | cut -d: -f1 | awk -v last="$last" '$1 > last { print; exit }')
    [ -n "$line" ] || return 1
    last=$line
  done
}

passphrase="test-passphrase-$(openssl rand -hex 6)"
backup() { # [extra env]
  env BACKUP_PASSPHRASE="$passphrase" BACKUP_DIR="$work/out" ENV=qa SRC_DIR="$root" POLL_S=0 PATH="$work/bin:$PATH" \
    "$@" "$root/.github/scripts/db-backup.sh" >"$work/log" 2>&1
}

# A backup as it was before YAW-357 (and as an environment without the cold chain still makes it): no cold-chain database.
check "an environment without the cold chain backs up as before" backup NO_COLDCHAIN=1 NO_INGRESS=1 NO_DIRECTORY=1 BACKUP_DIR="$work/old"
old_file=$(find "$work/old" -name 'qa-*.tar.gpg')
check "... saying that it has no directory to copy" contains "directory: no Samba AD in this environment" "$work/log"

rm -f "$work/actions"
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
check "... the cold-chain one too, with its TimescaleDB version" bash -c \
  'grep -q "^database coldchain_db (TimescaleDB [0-9.]*): 2 tables, $2 rows$" "$1"' _ "$work/log" "$((readings_at_backup + 2))"
check "... without its data" lacks secret-fridge "$work/log"
check "... says that the certificate was saved" contains "tls: certificate Secret yawar-tls saved" "$work/log"
check "... without printing its key" lacks "$tls_key_part" "$work/log"
check "... which is encrypted too" bash -c '! grep -qa secret-fridge "$1"' _ "$file"
check "... says how many accounts of the directory were saved" contains "directory: 2 accounts saved" "$work/log"
check "... without listing them" bash -c '! grep -q -e yw.recruit01 -e 11111111-1111 "$1"' _ "$work/log"
check "... the directory is encrypted too" bash -c '! grep -qa directory-of-the-backup "$1"' _ "$file"
# Samba AD is stopped for the copy (a consistent database) and started again; a tools Pod reads its volume meanwhile.
check "... stops Samba AD for the copy and starts it again" in_order "scale samba-ad --replicas=0" "wait pod/samba-ad-0" \
  "create pod yawar-ad-tools" "delete pod yawar-ad-tools" "scale samba-ad --replicas=1" "rollout status statefulset/samba-ad"
tools=$work/cluster/pod\ yawar-ad-tools.json
check "... the tools Pod runs the image of Samba AD on its volume claim" bash -c \
  'grep -q "registry.test/yawar/samba-ad:abc123" "$1" && grep -q "data-samba-ad-0" "$1"' _ "$tools"
check "... where Samba AD runs: same node selector, tolerations and pull secrets" bash -c \
  'grep -q "yawar.io/pool" "$1" && grep -q tolerations "$1" && grep -q regcred "$1"' _ "$tools"

mkdir -p "$work/opened" "$work/gnupg" && chmod 700 "$work/gnupg"
GNUPGHOME=$work/gnupg gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$file" 3<<<"$passphrase" |
  tar -C "$work/opened" -xf -
check "the archive holds both databases" bash -c 'test -s "$1/db/donors_db.dump" && test -s "$1/db/keycloak.dump"' _ "$work/opened"
check "... the rows of each table" grep -qP 'donors_db\tpublic.donor\t3' "$work/opened/rows.tsv"
check "... the cold-chain database" test -s "$work/opened/timescale/coldchain_db.dump"
check "... the TimescaleDB version it needs" grep -qx "$(echo "select extversion from pg_extension where extname = 'timescaledb'" | ts_sql)" "$work/opened/timescale/version"
check "... the rows of the hypertable as a whole, not of its chunks" grep -qP "coldchain_db\tpublic.reading\t$readings_at_backup\$" "$work/opened/rows.tsv"
check "... and no internal table of TimescaleDB" bash -c '! grep -q "_timescaledb_" "$1"' _ "$work/opened/rows.tsv"
check "... the Secret of the certificate of the public host" test -s "$work/opened/tls/yawar-tls.json"
check "... with its certificate and key" test "$(tls_field "$work/opened/tls/yawar-tls.json" data/tls.crt)$(tls_field "$work/opened/tls/yawar-tls.json" data/tls.key)" = \
  "$(tls_field "$work/tls-at-backup.json" data/tls.crt)$(tls_field "$work/tls-at-backup.json" data/tls.key)"
check "... its type" test "$(tls_field "$work/opened/tls/yawar-tls.json" type)" = kubernetes.io/tls
check "... the annotations by which cert-manager knows its issuer" test \
  "$(python3 -I -c 'import json, sys; a = json.load(open(sys.argv[1]))["metadata"]["annotations"]; print(a["cert-manager.io/issuer-name"], a["cert-manager.io/issuer-kind"], a["cert-manager.io/issuer-group"], a["cert-manager.io/certificate-name"])' "$work/opened/tls/yawar-tls.json" 2>/dev/null)" = \
  "letsencrypt-prod ClusterIssuer cert-manager.io yawar-tls"
check "... and its labels" test "$(python3 -I -c 'import json, sys; print(json.load(open(sys.argv[1]))["metadata"]["labels"]["controller.cert-manager.io/fao"])' "$work/opened/tls/yawar-tls.json" 2>/dev/null)" = true
check "... without what only the live object has" bash -c 'test -s "$1" && ! grep -q -e resourceVersion -e uid -e managedFields -e creationTimestamp -e last-applied -e "\"namespace\"" "$1"' _ "$work/opened/tls/yawar-tls.json"
check "... the directory: the data volume of Samba AD" bash -c \
  'tar -xOf "$1" ./private/sam.ldb | grep -qx directory-of-the-backup' _ "$work/opened/directory/samba.tar"
check "... without the LDAPS certificate, which belongs to the cluster" bash -c '! tar -tf "$1" | grep -q "^\./tls/."' _ "$work/opened/directory/samba.tar"
check "... and the number of its accounts with a digest of their ids" grep -Eqx '2 [0-9a-f]{64}' "$work/opened/directory/accounts"
check "... the n8n workflows" contains "demo workflow" "$work/opened/n8n-workflows.json"
check "... and the Keycloak administrator" contains keycloak-admin-secret "$work/opened/keycloak-admin-password"
echo "create database restored;" | sql postgres
docker exec -i "$PG_CONTAINER" pg_restore -U yawar_admin -d restored <"$work/opened/db/donors_db.dump"
check "the dump restores with its rows" test "$(echo 'select count(*) from donor' | sql restored)" = 3

# The version of TimescaleDB is pinned: a dump only restores into the version it was taken with (docs/DEPLOYMENT.md).
ts_pinned=$(sed -n 's/^timescale\/timescaledb:\([0-9][0-9]*\.[0-9][0-9]*\.[0-9][0-9]*\)-pg[0-9][0-9]*$/\1/p' <<<"$ts_image")
check "the chart pins an exact TimescaleDB version (no tag that can move)" test -n "$ts_pinned"
check "... which is the version the backup records" grep -qx "$ts_pinned" "$work/opened/timescale/version"
check "... and the one of the local stack" grep -q "image: $ts_image\$" "$root/deploy/local/compose.yaml"
check "... and of the integration tests of ms-cold-chain" bash -c \
  '! grep -rhoE "timescale/timescaledb:[^\"]*" "$1/ms-cold-chain/src/test" | grep -vqx "$2"' _ "$root" "$ts_image"

# The shutdown stops n8n before the backup (YAW-364): its workflows were exported to a file of the node, which the backup takes.
mkdir -p "$work/n8n-export" "$work/n8n-out"
echo '[{"name":"exported before the stop"}]' >"$work/n8n-export/workflows.json"
check "a backup with n8n stopped takes the workflows exported before" backup NO_N8N=1 N8N_EXPORT_FILE="$work/n8n-export/workflows.json" BACKUP_DIR="$work/n8n-out"
check "... saying so" contains "n8n: workflows exported before it was stopped" "$work/log"
check "... they are in the archive" bash -c 'GNUPGHOME=$(mktemp -d) gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$1"/qa-*.tar.gpg 3<<<"$2" | tar -xOf - ./n8n-workflows.json | grep -q "exported before the stop"' _ "$work/n8n-out" "$passphrase"
check "... and the file is removed from the node" test ! -e "$work/n8n-export/workflows.json"
check "with n8n stopped and nothing exported it says that there is nothing" backup NO_N8N=1 N8N_EXPORT_FILE="$work/n8n-export/none.json" BACKUP_DIR="$work/n8n-out"
check "... (not running)" contains "n8n: not running in this environment" "$work/log"

backup_fails() { ! backup "$@"; }
# A dump that fails: the backup fails, uploads nothing and leaves no partial object or file.
for failing in postgres coldchain; do
  rm -rf "$work/failed"
  check "a pg_dump that fails ($failing) fails the backup" backup_fails FAIL_DUMP="$failing" BACKUP_DIR="$work/failed"
  check "... because of that pg_dump" contains "ended on the node as Failed" "$work/log"
  check "... saying which database could not be dumped" grep -q "could not be dumped" "$work/log"
  check "... uploads nothing: no object, whole or partial, is left in the bucket" bash -c '[ -z "$(find "$1" -type f)" ]' _ "$work/s3"
  check "... reports no checksum" lacks "SHA256" "$work/log"
  check "... and saves no file" bash -c '[ -z "$(find "$1" -type f 2>/dev/null)" ]' _ "$work/failed"
  check "... nor leaves the passphrase in the parameter store" test ! -e "$work/ssm/value"
done
# The copy of the directory fails: no backup, nothing uploaded, and Samba AD is not left stopped.
rm -rf "$work/failed" "$work/actions"
check "a copy of the directory that fails fails the backup" backup_fails FAIL_DIRECTORY=save BACKUP_DIR="$work/failed"
check "... saying so" contains "the directory could not be copied" "$work/log"
check "... uploads nothing" bash -c '[ -z "$(find "$1" -type f)" ]' _ "$work/s3"
check "... saves no file" bash -c '[ -z "$(find "$1" -type f 2>/dev/null)" ]' _ "$work/failed"
check "... and starts Samba AD again" in_order "scale samba-ad --replicas=0" "delete pod yawar-ad-tools" "scale samba-ad --replicas=1"

# The tools Pod never runs: no backup, and Samba AD is not left stopped because the copy could not start.
rm -rf "$work/failed" "$work/actions"
check "a tools Pod that does not run in time fails the backup" backup_fails FAIL_DIRECTORY=pod BACKUP_DIR="$work/failed"
check "... saying so" contains "the helper Pod yawar-ad-tools was not running after" "$work/log"
check "... and why, as the cluster says it" contains "untolerated taint" "$work/log"
check "... uploads nothing" bash -c '[ -z "$(find "$1" -type f)" ]' _ "$work/s3"
check "... and starts Samba AD again" in_order "scale samba-ad --replicas=0" "wait pod/yawar-ad-tools" "delete pod yawar-ad-tools" "scale samba-ad --replicas=1"
check "the tools Pod runs where the volume is: the node selector and tolerations of Samba AD" bash -c \
  'grep -q "\"nodeSelector\": *{\"yawar.io/pool\": *\"platform\"}" "$1" && grep -q "\"tolerations\": *\[{\"key\": *\"yawar.io/pool\"" "$1"' _ "$work/cluster/pod yawar-ad-tools.json"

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
# The cold chain kept working after the backup: readings lost, a new fridge, a table of a newer migration.
ts_sql <<'SQL'
delete from reading where ts > now() - interval '1 day';
insert into fridge values ('f3', 'added-later');
create table newer_coldchain_migration (id int);
SQL
readings_changed=$(readings)
# The environment was created again: a fresh directory, where the same user has another object id, and something more.
directory fresh-directory 99999999-9999-9999-9999-999999999999 cluster-bind-password
echo made-later >"$work/ad-volume/private/newer.ldb"
directory_db() { cat "$work/ad-volume/private/sam.ldb"; }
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
check "... in the cold chain either" test "$(readings)" = "$readings_changed"
check "... nor in the directory" test "$(directory_db)" = fresh-directory
# --- only the certificate (ONLY=tls): what a deployment runs before the chart is installed, so that the Ingress finds
# the certificate and cert-manager does not ask Let's Encrypt for another one (YAW-358). No database is touched.
tls_only() { restore ONLY=tls "$@"; }
restored_crt() { tls_field "$work/cluster/yawar-tls.json" data/tls.crt; }
rm -f "$work/cluster/yawar-tls.json" # a recreated environment has no certificate yet
check "the certificate alone can be restored" tls_only PUBLIC_URL=https://qa.yawar.example
check "... it is the one of the backup" test "$(restored_crt)" = "$(tls_field "$work/tls-at-backup.json" data/tls.crt)"
check "... with the issuer annotations" grep -q '"cert-manager.io/issuer-name": *"letsencrypt-prod"' "$work/cluster/yawar-tls.json"
check "... says so, with the host" contains "tls: certificate of qa.yawar.example restored" "$work/log"
check "... touches no database and stops no service" bash -c '[ "$1" = 1 ] && [ "$2" = "$3" ] && ! grep -q scale "$4"' _ "$(donors)" "$(readings)" "$readings_changed" "$work/actions"
check "... prints no key" lacks "$tls_key_part" "$work/log"
check "restoring it again keeps the certificate of the cluster" tls_only PUBLIC_URL=https://qa.yawar.example
check "... saying so" contains "is kept" "$work/log"
check "... without writing the Secret again" bash -c '! grep -q "secret yawar-tls" "$1" 2>/dev/null' _ "$work/actions"
rm -f "$work/cluster/yawar-tls.json"
check "a certificate for another host is skipped, not an error" tls_only PUBLIC_URL=https://other.yawar.example
check "... saying why" contains "not for the host other.yawar.example" "$work/log"
check "... and that cert-manager will request a new one" contains "cert-manager will request a new one" "$work/log"
check "... and it is not created" test ! -e "$work/cluster/yawar-tls.json"
# A certificate with 15 days or less left is not worth restoring: cert-manager is about to renew it anyway.
mkdir -p "$work/expiring" "$work/gnupg2" && chmod 700 "$work/gnupg2"
GNUPGHOME=$work/gnupg2 gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$file" 3<<<"$passphrase" |
  tar -C "$work/expiring" -xf -
cp -r "$work/expiring" "$work/tampered"
tls_secret "$work/expiring-live.json" qa.yawar.example 10
python3 -I -c 'import json, sys
saved = json.load(open(sys.argv[1])); saved["data"] = json.load(open(sys.argv[2]))["data"]; json.dump(saved, open(sys.argv[1], "w"))' \
  "$work/expiring/tls/yawar-tls.json" "$work/expiring-live.json" 2>/dev/null || true
repack "$work/expiring" expiring
check "a certificate with 15 days or less left is skipped" tls_only FILE="$work/expiring.tar.gpg" PUBLIC_URL=https://qa.yawar.example
check "... saying why" contains "15 days or less left" "$work/log"
check "... and it is not created" test ! -e "$work/cluster/yawar-tls.json"
# The cluster holds one that is about to expire, the backup a good one: the good one replaces it.
cp "$work/expiring-live.json" "$work/cluster/yawar-tls.json"
check "a certificate of the cluster that is about to expire is replaced by the one of the backup" tls_only PUBLIC_URL=https://qa.yawar.example
check "... with a replace" contains "replace secret yawar-tls" "$work/actions"
check "... it is the one of the backup" test "$(restored_crt)" = "$(tls_field "$work/tls-at-backup.json" data/tls.crt)"
rm -f "$work/cluster/yawar-tls.json"
check "without a public host the certificate is skipped" tls_only NO_INGRESS=1
check "... saying why" contains "public host is not known" "$work/log"
check "a backup made before this change has no certificate: it is skipped" tls_only FILE="$old_file" PUBLIC_URL=https://qa.yawar.example
check "... saying that cert-manager will request one" contains "no certificate in this backup" "$work/log"
check "an unknown part is refused" refused ONLY=databases

# A backup of another TimescaleDB version cannot be restored here: it stops before anything changes.
mkdir -p "$work/tampered/timescale"
echo 9.9.9 >"$work/tampered/timescale/version"
repack "$work/tampered" other-version
check "a backup of another TimescaleDB version is refused" refused FILE="$work/other-version.tar.gpg"
check "... saying which one it needs" contains "TimescaleDB 9.9.9" "$work/log"
check "... and nothing changed" bash -c '[ "$1" = 1 ] && [ "$2" = "$3" ]' _ "$(donors)" "$(readings)" "$readings_changed"
check "a backup with the cold chain is refused where there is no TimescaleDB" refused NO_COLDCHAIN=1
check "... saying so" contains "no TimescaleDB" "$work/log"
check "... and nothing changed" test "$(donors)" = 1
check "a backup with the directory is refused where there is no Samba AD" refused NO_DIRECTORY=1
check "... saying so" contains "no Samba AD" "$work/log"
check "... and nothing changed" bash -c '[ "$1" = 1 ] && [ "$2" = fresh-directory ]' _ "$(donors)" "$(directory_db)"

check "make db-restore succeeds" restore
check "... puts the directory of the backup back" test "$(directory_db)" = directory-of-the-backup
check "... removes what the backup did not have" test ! -e "$work/ad-volume/private/newer.ldb"
check "... keeps the LDAPS certificate of this cluster" grep -qx certificate-of-this-cluster "$work/ad-volume/tls/cert.pem"
check "... checks that every account has the object id of the backup" contains "directory restored: 2 accounts (ids match)" "$work/log"
check "... with Samba AD stopped meanwhile" in_order "scale samba-ad --replicas=0" "create pod yawar-ad-tools" \
  "delete pod yawar-ad-tools" "scale samba-ad --replicas=1" "rollout status statefulset/samba-ad"
check "... after Keycloak is stopped and before it starts, so that it finds the same ids" in_order \
  "scale keycloak --replicas=0" "scale samba-ad --replicas=0" "rollout status statefulset/samba-ad" "scale keycloak --replicas=1"
# The directory of the backup holds the bind password it had then; Keycloak binds with SVC_KEYCLOAK of this cluster.
check "... sets the bind account of Keycloak to the password of this cluster" bash -c \
  'grep -q "setpassword svc.keycloak" "$1" && [ "$(cat "$2")" = cluster-bind-password ]' _ "$work/actions" "$work/ad-volume/bind-password"
check "... and says so" contains "set to the one of this cluster" "$work/log"
check "... printing neither password" bash -c '! grep -q -e cluster-bind-password -e bind-password-at-backup "$1"' _ "$work/log"
check "... brings the rows back" test "$(donors)" = 3
check "... removes what the backup did not have" test "$(echo "select to_regclass('newer_migration') is null" | sql donors_db)" = t
check "... leaves the tables to the owner of the database" test \
  "$(echo "select tableowner from pg_tables where tablename = 'donor'" | sql donors_db)" = donors_app
check "... restores Keycloak" test "$(echo 'select username from user_entity' | sql keycloak)" = secret-username
check "... puts the certificate back too, taking the host from the Ingress" test "$(restored_crt)" = "$(tls_field "$work/tls-at-backup.json" data/tls.crt)"
check "... before any service is stopped" bash -c \
  '[ "$(grep -n "secret yawar-tls" "$1" | head -1 | cut -d: -f1)" -lt "$(grep -n "replicas=0" "$1" | head -1 | cut -d: -f1)" ]' _ "$work/actions"
check "... brings the readings of the cold chain back" test "$(readings)" = "$readings_at_backup"
check "... and its other tables" test "$(echo 'select count(*) from fridge' | ts_sql)" = 2
check "... removes what the backup did not have" test "$(echo "select to_regclass('newer_coldchain_migration') is null" | ts_sql)" = t
check "... reading is still a hypertable" test "$(echo "select count(*) from timescaledb_information.hypertables where hypertable_name = 'reading'" | ts_sql)" = 1
check "... with its compressed chunks" test "$(echo "select count(*) > 0 from timescaledb_information.chunks where hypertable_name = 'reading' and is_compressed" | ts_sql)" = t
check "... and the continuous aggregate has its rows" test "$(echo 'select count(*) > 0 from reading_5min' | ts_sql)" = t
check "... owned by the role of ms-cold-chain" test "$(echo "select tableowner from pg_tables where tablename = 'reading'" | ts_sql)" = coldchain_app
check "... which can write readings again (the restore mode is off)" bash -c 'echo "insert into reading values (now() + interval '"'"'3 days'"'"', '"'"'f1'"'"', 1.0)" | docker exec -i "$TS_CONTAINER" psql -q -v ON_ERROR_STOP=1 -U coldchain_app -d coldchain_db'
check "... reports the cold-chain database" contains "database coldchain_db restored" "$work/log"
check "... stops ms-cold-chain while its database is replaced and starts it again" bash -c \
  'grep -q "scale ms-cold-chain --replicas=0" "$1" && grep -q "scale ms-cold-chain --replicas=1" "$1"' _ "$work/actions"
check "... printing none of its data" lacks secret-fridge "$work/log"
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
check "... for the directory too" test "$(directory_db)" = directory-of-the-backup
check "a bind account that already has the password of the cluster is left alone" restore SVC_SECRET=bind-password-at-backup
check "... no password is set" lacks setpassword "$work/actions"
# The copy cannot be put back: the restore fails, Keycloak stays stopped (it must not see a half directory) and running it
# again finishes the work.
check "a directory that cannot be put back fails the restore" refused FAIL_DIRECTORY=restore
check "... saying so" contains "could not be put back" "$work/log"
check "... and that the services stay stopped, the directory too" contains "stay stopped" "$work/log"
check "... Keycloak is not started" lacks "scale keycloak --replicas=1" "$work/actions"
check "... and running it again is safe" restore
check "... the directory is back" test "$(directory_db)" = directory-of-the-backup
# Accounts whose ids are not the ones the backup lists: the same.
cp -r "$work/opened" "$work/wrong-accounts"
echo "2 $(printf '0%.0s' $(seq 64))" >"$work/wrong-accounts/directory/accounts"
repack "$work/wrong-accounts" wrong-accounts
check "a directory whose accounts are not the ones of the backup fails the restore" refused FILE="$work/wrong-accounts.tar.gpg"
check "... saying so" contains "are not the ones of the backup" "$work/log"
check "... Keycloak is not started" lacks "scale keycloak --replicas=1" "$work/actions"
check "... and the good backup restores afterwards" restore
check "... for the cold chain too" test "$(readings)" = "$readings_at_backup"
# A backup made before YAW-357 has no cold-chain database: it still restores and leaves that database alone.
echo "insert into fridge values ('f9', 'kept')" | ts_sql
check "a backup made before this change still restores" restore FILE="$old_file"
check "... saying that it has no cold-chain database" contains "no cold-chain database" "$work/log"
check "... leaving the cold chain as it is" test "$(echo 'select count(*) from fridge' | ts_sql)" = 3
check "... and ms-cold-chain running" lacks "ms-cold-chain" "$work/actions"
# A backup made before YAW-359 has no directory. In the environment it was taken from, the staff ids Keycloak holds are
# in the directory: it restores, the directory stays and no account is removed.
check "a backup without the directory still restores where its staff accounts are" restore FILE="$old_file"
check "... saying that it has no directory" contains "this backup has no directory" "$work/log"
check "... leaving the directory of this environment as it is" test "$(directory_db)" = directory-of-the-backup
check "... and running" lacks "samba-ad" "$work/actions"
check "... removing no account from Keycloak" lacks "remove imported users" "$work/actions"
check "... not even when asked to: there is nothing to reset" restore FILE="$old_file" RESET_STAFF_ACCOUNTS=1
check "... (no account removed)" lacks "remove imported users" "$work/actions"
# In an environment created again the directory is another one: Keycloak would hold accounts it cannot match. The restore
# stops before anything changes, unless RESET_STAFF_ACCOUNTS=1 says that those accounts may be removed from Keycloak.
directory fresh-directory 99999999-9999-9999-9999-999999999999 cluster-bind-password
echo "delete from donor where id = 3" | sql donors_db
check "a backup without the directory is refused where its staff accounts are not in the directory" refused FILE="$old_file"
check "... saying why" contains "are not in the directory of this environment" "$work/log"
check "... naming the two options" bash -c \
  'grep -q "RESET_STAFF_ACCOUNTS=1" "$1" && grep -q "a backup that holds the directory" "$1"' _ "$work/log"
check "... before anything changes: the databases" test "$(donors)" = 2
check "... the directory" test "$(directory_db)" = fresh-directory
check "... the certificate and the services" test ! -e "$work/actions"
check "with RESET_STAFF_ACCOUNTS=1 it restores" restore FILE="$old_file" RESET_STAFF_ACCOUNTS=1
check "... removing the imported staff accounts from Keycloak before the realm is applied" in_order \
  "rollout status deployment/keycloak" "remove imported users yawar-qa" "replace job"
check "... saying how many" contains "staff accounts removed from Keycloak: 1" "$work/log"
check "... bringing the rows back" test "$(donors)" = 3
check "... leaving the directory of this environment as it is" test "$(directory_db)" = fresh-directory
check "... and running" lacks "samba-ad" "$work/actions"
check "a realm that cannot be applied again fails the restore" refused REALM_JOB_FAILS=1
check "... saying where to look" contains "keycloak-config" "$work/log"
check "a cluster without the Job of the realm restores, with a warning" restore NO_REALM_JOB=1
check "... that says what to do" contains "deploy the environment again" "$work/log"
echo 'blood type key check FAILED: 2 of 2 stored values unreadable' >"$work/donors-log"
check "a key that cannot read the blood types fails the restore" refused

# --- backups kept in the bucket (YAW-360): what the shutdown of an environment uses. Nothing is asked, nothing is
# downloaded; the backup stays under backups/<env>/ with its SHA-256, and the latest 5 are kept.
echo '{"message":"blood type key check: 2 stored values readable"}' >"$work/donors-log"
kept_dir=$work/s3/backups/qa
kept() { find "$kept_dir" -name 'qa-*.tar.gpg' 2>/dev/null | wc -l | tr -d ' '; }
plant() { # <time of the name>: an older backup with its checksum
  mkdir -p "$kept_dir"
  echo "older backup $1" >"$kept_dir/qa-$1.tar.gpg"
  (cd "$kept_dir" && sha256sum "qa-$1.tar.gpg" >"qa-$1.tar.gpg.sha256")
}
s3_order() { # <action>...: each among the actions on the bucket, after the one before
  local last=0 line action
  for action in "$@"; do
    line=$(grep -n -- "$action" "$work/s3-actions" 2>/dev/null | cut -d: -f1 | awk -v last="$last" '$1 > last { print; exit }')
    [ -n "$line" ] || return 1
    last=$line
  done
}
for n in 1 2 3 4 5 6; do plant "2020010${n}T000000Z"; done
mkdir -p "$work/s3/backups/production"
echo other >"$work/s3/backups/production/production-20200101T000000Z.tar.gpg"
echo notes >"$kept_dir/notes.txt"
# Nothing is removed before the new backup is in the bucket and verified.
check "a kept backup that fails removes no older backup" backup_fails STORE=bucket FAIL_DUMP=postgres
check "... (the six are there)" test "$(kept)" = 6
check "an upload that does not match the checksum of the node fails the backup" backup_fails STORE=bucket CORRUPT_UPLOAD=1
check "... saying so" contains "does not match the checksum of the node" "$work/log"
check "... is not kept as a backup, and no older one is removed" bash -c '[ "$1" = 6 ] && [ -f "$2/qa-20200101T000000Z.tar.gpg" ]' _ "$(kept)" "$kept_dir"
check "a kept backup needs BACKUP_PASSPHRASE: nothing is asked" backup_fails STORE=bucket BACKUP_PASSPHRASE=
check "... and makes none" test "$(kept)" = 6
check "an unknown STORE is refused" backup_fails STORE=tape
rm -f "$work/s3-actions"
check "make db-backup STORE=bucket succeeds" backup STORE=bucket BACKUP_DIR="$work/none"
newest=$(find "$kept_dir" -name 'qa-*.tar.gpg' ! -name 'qa-2020*' | LC_ALL=C sort | tail -n1)
newest_name=$(basename "${newest:-missing}")
check "... keeps the backup under backups/<env>/, named after the environment and the UTC time" bash -c \
  '[[ $1 =~ ^qa-[0-9]{8}T[0-9]{6}Z\.tar\.gpg$ ]]' _ "$newest_name"
check "... with its SHA-256 next to it" bash -c 'cd "$1" && sha256sum --quiet -c "$2.sha256"' _ "$kept_dir" "$newest_name"
check "... which is the one it reports" contains "SHA256 $(sha256sum "${newest:-/dev/null}" | cut -d' ' -f1)" "$work/log"
check "... says where it is" contains "Backup kept: s3://yawar-qa-downloads-123456789012/backups/qa/$newest_name" "$work/log"
check "... downloads nothing" test ! -e "$work/none"
check "... is encrypted" bash -c '! grep -qa -e secret-username -e keycloak-admin-secret "$1"' _ "${newest:-/dev/null}"
check "... keeps the latest 5" test "$(kept)" = 5
check "... removing the oldest ones with their checksums" bash -c '[ -z "$(find "$1" -name "qa-2020010[12]T*")" ]' _ "$kept_dir"
check "... only after the new one was uploaded and read back" s3_order "upload backups/qa/$newest_name" \
  "read backups/qa/$newest_name" "delete backups/qa/qa-20200101T000000Z.tar.gpg"
check "... touches nothing else in the bucket" bash -c 'test -f "$1/notes.txt" && test -f "$2"' _ "$kept_dir" \
  "$work/s3/backups/production/production-20200101T000000Z.tar.gpg"
check "... leaves no passphrase in the parameter store" test ! -e "$work/ssm/value"
check "... nor in the log" lacks "$passphrase" "$work/log"
# A deployment must tell a first start from an environment that lost its backups (YAW-364).
check "... and records in SSM that the environment has a backup" test "$(cat "$work/backup-record" 2>/dev/null)" = "/yawar/qa/backups/latest backups/qa/$newest_name"

# The latest one is the one with the latest UTC time in its name, whatever was written last.
plant 20190101T000000Z
echo "delete from donor where id = 3" | sql donors_db
rm -f "$work/data-origin"
check "the latest backup of the bucket can be restored" restore FILE=latest
check "... the cluster remembers which backup its data comes from" test "$(cat "$work/data-origin" 2>/dev/null)" = "backup:backups/qa/$newest_name"
check "... the latest by the time of its name" contains "backups/qa/$newest_name" "$work/log"
check "... brings the rows back" test "$(donors)" = 3
check "... and stays in the bucket, with the others" bash -c 'test -f "$1" && [ "$2" = 6 ]' _ "${newest:-missing}" "$(kept)"
echo "delete from donor where id = 3" | sql donors_db
cp "$newest.sha256" "$work/sidecar"
echo "$(printf '0%.0s' $(seq 64))  $newest_name" >"$newest.sha256"
check "a latest backup that does not match its SHA-256 is refused" refused FILE=latest
check "... saying so" contains "does not match its SHA-256" "$work/log"
check "... before anything changes" bash -c '[ "$1" = 2 ] && [ ! -e "$2" ]' _ "$(donors)" "$work/actions"
rm -f "$newest.sha256"
check "... and so is one without its SHA-256" refused FILE=latest
check "... saying so" contains "has no SHA-256" "$work/log"
check "... before anything changes" bash -c '[ "$1" = 2 ] && [ ! -e "$2" ]' _ "$(donors)" "$work/actions"
cp "$work/sidecar" "$newest.sha256"
mv "$kept_dir" "$work/kept-aside"
status=0
restore FILE=latest || status=$?
check "without a backup in the bucket nothing is restored, with a status of its own (3)" test "$status" = 3
check "... saying so" contains "no backup of qa" "$work/log"
mv "$work/kept-aside" "$kept_dir"
check "a file of the PC still restores, as before" restore

# What the deployment of a recreated environment runs before the chart is installed (YAW-364): the certificate of the
# latest backup, through db-restore.sh and SSM. The node has no Ingress yet, and the token of a workflow cannot list the
# secrets of the environment (the deployment has checked DONORS_BLOOD_TYPE_KEY itself).
rm -f "$work/cluster/yawar-tls.json" "$work/data-origin"
: >"$work/secret-names"
check "the certificate of the latest backup is restored before the chart exists, through db-restore.sh and SSM" \
  restore ONLY=tls FILE=latest NO_INGRESS=1 PUBLIC_URL=https://qa.yawar.example SKIP_BLOOD_KEY_CHECK=1
check "... from the latest backup of the bucket" contains "backups/qa/$newest_name" "$work/log"
check "... the node ran the restore of the certificate only" bash -c 'grep -q "ONLY=tls" "$1" && grep -q "^tls: " "$2"' _ "$work/commands" "$work/log"
check "... touches no database, stops no service" bash -c '[ "$1" = 3 ] && ! grep -q scale "$2" 2>/dev/null' _ "$(donors)" "$work/actions"
check "... and does not say that the cluster has its data" test ! -e "$work/data-origin"
check "... without the list of secrets and without being told, it is refused as before" refused ONLY=tls FILE=latest NO_INGRESS=1 PUBLIC_URL=https://qa.yawar.example
echo DONORS_BLOOD_TYPE_KEY >"$work/secret-names"

if [ "$failures" -ne 0 ]; then
  cat "$work/log"
  echo "$failures test(s) failed"
  exit 1
fi
echo "All backup and restore tests passed."
