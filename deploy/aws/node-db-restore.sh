#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root): REPLACES the databases of the environment with the ones of a backup of
# make db-backup (YAW-245), the cold-chain database of TimescaleDB included when the backup has it (YAW-357). The
# services that write to them are stopped meanwhile. No data is printed.
# A wrong passphrase or a damaged file stop it before anything is touched; if it fails later, the services stay
# stopped and running it again is safe.
#
# The certificate of the public host comes back too (YAW-358), before any service is stopped, unless the cluster holds a
# good one. ONLY=tls restores nothing else: a deployment runs it before the chart is installed, so that the Ingress
# finds its certificate and cert-manager requests none; it needs no database and creates the namespace if it is missing.
#
# The directory of Samba AD comes back too when the backup has it (YAW-359): its data volume is replaced while Keycloak is
# stopped, so that Keycloak starts on the accounts it knows (same object ids, passwords and groups). A backup without it
# leaves the directory of the environment alone. If that directory does not hold the staff accounts of the Keycloak of
# the backup (the environment was created again), the restore stops before anything changes: Keycloak could not list its
# users. RESET_STAFF_ACCOUNTS=1 restores it anyway and removes those accounts from Keycloak before the realm is applied.
#
# Env: ONLY ("" | tls), PUBLIC_URL (the public address; without it the host of the Ingress of the cluster is used),
#      RESET_STAFF_ACCOUNTS ("" | 1), EXPECTED_SHA256 (of the object, YAW-360: checked before it is opened),
#      ENVIRONMENT (qa|production), BUCKET, OBJECT, PASSPHRASE_PARAMETER, SRC_DIR,
#      DB_MODE (in-cluster | rds, default in-cluster). With rds the databases and their owner roles must already exist
#      (the Job rds-bootstrap of the chart) and the restore runs in a Pod inside the cluster against the RDS endpoint.
set -euo pipefail
export PATH=$PATH:/snap/bin
: "${ENVIRONMENT:?}" "${BUCKET:?}" "${OBJECT:?}" "${PASSPHRASE_PARAMETER:?}"
only=${ONLY:-}
case $only in "" | tls) ;; *) echo "ONLY must be tls or empty, not '$only'; nothing was changed" >&2; exit 2 ;; esac
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
work=$(mktemp -d)
mkdir -m 700 "$work/gnupg" "$work/data"

declare -A replicas=()
replacing=no
finish() {
  status=$?
  if [ "$status" -ne 0 ] && [ "$replacing" = yes ]; then
    also=""
    if [ "$ad_stopped" = yes ]; then also=", the directory (samba-ad) too"; fi
    echo "the restore did not finish: ${!replicas[*]} stay stopped$also; fix the cause and run it again" >&2
  elif [ "$status" -ne 0 ]; then
    start_writers || true
  fi
  ad_tools_stop
  db_tools_stop
  rm -rf "$work"
}
trap finish EXIT
[ "$only" = tls ] || db_tools_start

pg() { pg_exec "$1"; } # <command using $POSTGRES_USER>, stdin passed through
sql() { pg "psql -q -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d $1 -tA"; } # <database>, statements on stdin
ts_sql() { ts_exec "psql -X -q -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d $1 -tA"; } # the same on TimescaleDB

# Every table of <database> has exactly the rows it had in the backup; prints "<n> tables, <m> rows".
check_rows() { # <database> <sql | ts_sql>
  awk -F'\t' -v db="$1" '$1 == db' "$work/data/rows.tsv" >"$work/expected"
  awk -F'\t' '{ printf "select \047%s\047, \047%s\047, count(*) from %s;\n", $1, $2, $2 }' "$work/expected" >"$work/count.sql"
  "$2" "$1" <"$work/count.sql" | tr '|' '\t' >"$work/actual"
  if ! diff <(sort "$work/expected") <(sort "$work/actual") >/dev/null; then
    echo "database $1: the row counts differ from the backup" >&2
    exit 1
  fi
  awk -F'\t' '{ t++; r += $3 } END { printf "%d tables, %d rows", t, r }' "$work/expected"
}

start_writers() {
  local app
  for app in "${!replicas[@]}"; do
    kubectl -n "$NS" scale "$(workload_kind "$app")" "$app" --replicas="${replicas[$app]}" >/dev/null
  done
}

aws s3 cp --only-show-errors "s3://$BUCKET/$OBJECT" "$work/backup.tar.gpg"
if [ -n "${EXPECTED_SHA256:-}" ] && [ "$(sha256sum "$work/backup.tar.gpg" | cut -d' ' -f1)" != "$EXPECTED_SHA256" ]; then
  echo "the backup s3://$BUCKET/$OBJECT does not match its SHA-256: damaged or changed; nothing was changed" >&2
  exit 1
fi
passphrase=$(aws ssm get-parameter --name "$PASSPHRASE_PARAMETER" --with-decryption --query Parameter.Value --output text)
GNUPGHOME="$work/gnupg" gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$work/backup.tar.gpg" \
  3<<<"$passphrase" | tar -C "$work/data" -xf - ||
  { echo "the backup cannot be read: wrong passphrase or damaged file; nothing was changed" >&2; exit 1; }
unset passphrase
GNUPGHOME="$work/gnupg" gpgconf --kill all >/dev/null 2>&1 || true
[ -f "$work/data/rows.tsv" ] || { echo "this file is not a Yawar backup; nothing was changed" >&2; exit 1; }

# The certificate of the public host. Never an error by itself: without it cert-manager requests a new one.
restore_tls() {
  local host=${PUBLIC_URL:-} file found=no
  host=${host#*://}
  host=${host%%[:/]*}
  [ -n "$host" ] || host=$(tls_ingress_host)
  for file in "$work"/data/tls/*.json; do
    [ -f "$file" ] || continue
    found=yes
    if [ -z "$host" ]; then
      echo "tls: the public host is not known (no PUBLIC_URL and no Ingress with TLS here): the certificate of the backup is not restored; cert-manager will request a new one"
      return 0
    fi
    tls_restore "$file" "$host"
  done
  [ "$found" = yes ] ||
    echo "tls: no certificate in this backup (made before YAW-358, or where none was served): cert-manager will request a new one"
}
if [ "$only" = tls ]; then
  restore_tls
  exit 0
fi

has_key=$(kubectl -n "$NS" get secret ms-donors-secrets --ignore-not-found \
  -o 'go-template={{with index .data "DONORS_BLOOD_TYPE_KEY"}}yes{{end}}')
[ "$has_key" = yes ] || { echo "the cluster has no blood type key: deploy the environment first" >&2; exit 1; }

declare -A owners=()
for dump in "$work"/data/db/*.dump; do
  db=$(basename "$dump" .dump)
  [[ $db =~ ^[a-z0-9_]+$ ]] || { echo "unexpected database name" >&2; exit 1; }
  owners[$db]=$(sql postgres <<<"select pg_get_userbyid(datdba) from pg_database where datname = '$db';")
  [ -n "${owners[$db]}" ] || { echo "the database $db does not exist here: deploy the environment first" >&2; exit 1; }
done

# The cold-chain database, if the backup has it. Checked here, before anything is touched: it needs the TimescaleDB of
# this environment, in the version the dump was taken with (TimescaleDB restores a dump only into the same version).
ts_dump=$work/data/timescale/$TS_DB.dump
ts_owner=""
if [ -f "$ts_dump" ]; then
  ts_present || {
    echo "the backup holds the cold-chain database, but this environment has no TimescaleDB (pod $TS_POD): deploy it" \
      "with the cold chain first; nothing was changed" >&2
    exit 1
  }
  ts_want=$(tr -d '[:space:]' <"$work/data/timescale/version" 2>/dev/null || true)
  [[ $ts_want =~ ^[0-9][0-9A-Za-z.+-]*$ ]] || { echo "the backup does not say its TimescaleDB version; nothing was changed" >&2; exit 1; }
  ts_have=$(ts_sql postgres <<<"select default_version from pg_available_extensions where name = 'timescaledb';")
  if [ "$ts_want" != "$ts_have" ]; then
    echo "the backup was taken with TimescaleDB $ts_want and this environment runs TimescaleDB ${ts_have:-none}: deploy the" \
      "commit of the backup (timescaledb.image of the chart) and restore again; nothing was changed" >&2
    exit 1
  fi
  ts_owner=$(ts_sql postgres <<<"select pg_get_userbyid(datdba) from pg_database where datname = '$TS_DB';")
  [[ $ts_owner =~ ^[a-z0-9_]+$ ]] || { echo "the database $TS_DB does not exist here: deploy the environment first" >&2; exit 1; }
else
  echo "this backup has no cold-chain database (made before YAW-357, or where the cold chain does not run): $TS_DB stays as it is"
fi

# The directory, if the backup has it. Checked here, before anything is touched.
ad_copy=$work/data/directory
restore_directory=no
reset_staff=no
staff_total=0
staff_missing=0
if [ -f "$ad_copy/samba.tar" ]; then
  ad_present || {
    echo "the backup holds the directory, but this environment has no Samba AD (StatefulSet $AD_STS): deploy it first;" \
      "nothing was changed" >&2
    exit 1
  }
  [[ $(cat "$ad_copy/accounts" 2>/dev/null) =~ ^[0-9]+\ [0-9a-f]{64}$ ]] ||
    { echo "the backup does not list the accounts of its directory; nothing was changed" >&2; exit 1; }
  restore_directory=yes
elif ad_present; then
  # Keycloak knows a staff account by its directory object id. The ones its dump holds must be in this directory.
  if [ -f "$work/data/db/keycloak.dump" ]; then
    kc_dump_staff_ids <"$work/data/db/keycloak.dump" >"$work/staff-ids" ||
      { echo "the staff accounts of the Keycloak of the backup could not be read; nothing was changed" >&2; exit 1; }
    ad_live_ids >"$work/directory-ids" ||
      { echo "the accounts of the directory of this environment (pod $AD_POD) could not be read; nothing was changed" >&2; exit 1; }
    staff_total=$(grep -c . "$work/staff-ids" || true)
    staff_missing=$(grep -cvxFf "$work/directory-ids" "$work/staff-ids" || true)
  fi
  if [ "$staff_missing" -gt 0 ] && [ "${RESET_STAFF_ACCOUNTS:-}" != 1 ]; then
    echo "this backup has no directory (made before YAW-359) and $staff_missing of the $staff_total staff accounts of its" \
      "Keycloak are not in the directory of this environment (it was created again since): Keycloak could not list its" \
      "users and the realm could not be applied. Nothing was changed. Either restore a backup that holds the directory" \
      "(make one, with this version, in the environment those accounts belong to), or run the restore again with" \
      "RESET_STAFF_ACCOUNTS=1: the $staff_total staff accounts are removed from Keycloak and created again, with new" \
      "ids, at their next sign-in; what refers to their old ids no longer matches them" >&2
    exit 1
  fi
  if [ "$staff_missing" -gt 0 ]; then
    reset_staff=yes
    echo "WARNING: this backup has no directory (made before YAW-359) and $staff_missing of the $staff_total staff accounts" \
      "of its Keycloak are not in the directory of this environment: RESET_STAFF_ACCOUNTS=1, they are removed from" \
      "Keycloak before the realm is applied" >&2
  else
    echo "this backup has no directory (made before YAW-359): the directory of this environment stays as it is; it holds the" \
      "$staff_total staff accounts of the Keycloak of the backup, so no account changes"
  fi
fi

restore_tls # every check passed; before any service is stopped

stop_writer() { # <workload>
  local current
  current=$(kubectl -n "$NS" get "$(workload_kind "$1")" "$1" --ignore-not-found -o 'jsonpath={.spec.replicas}')
  [ -n "$current" ] || return 0
  replicas[$1]=$current
  kubectl -n "$NS" scale "$(workload_kind "$1")" "$1" --replicas=0 >/dev/null
  echo "stopped $1"
}
# keycloak writes to "keycloak"; the service ms-<name> to <name>_db.
for db in "${!owners[@]}"; do
  app=$db
  if [[ $db == *_db ]]; then
    app=ms-${db%_db}
    app=${app//_/-}
  fi
  stop_writer "$app"
done
if [ -n "$ts_owner" ]; then stop_writer ms-cold-chain; fi

replacing=yes
for db in "${!owners[@]}"; do
  owner=${owners[$db]}
  [[ $owner =~ ^[a-z0-9_]+$ ]] || { echo "unexpected owner name" >&2; exit 1; }
  sql postgres <<SQL
drop database $db with (force);
create database $db owner $owner;
revoke all on database $db from public;
SQL
  pg "pg_restore -U \"\$POSTGRES_USER\" -d $db --no-owner --role=$owner --exit-on-error" <"$work/data/db/$db.dump"
  counts=$(check_rows "$db" sql)
  echo "database $db restored: $counts (counts match)"
done

# The cold-chain database, with the procedure TimescaleDB documents for pg_restore: a new database with the extension,
# timescaledb_pre_restore(), pg_restore of the custom-format dump, timescaledb_post_restore(). The superuser restores it,
# so the catalog of the extension and the owner of every table (the role of ms-cold-chain) come back as they were.
if [ -n "$ts_owner" ]; then
  ts_sql postgres <<SQL
drop database $TS_DB with (force);
create database $TS_DB owner $ts_owner;
revoke all on database $TS_DB from public;
SQL
  ts_sql "$TS_DB" >/dev/null <<'SQL'
create extension if not exists timescaledb;
select timescaledb_pre_restore();
SQL
  ts_exec "pg_restore -U \"\$POSTGRES_USER\" -d $TS_DB --exit-on-error" <"$ts_dump"
  ts_sql "$TS_DB" >/dev/null <<<'select timescaledb_post_restore();'
  counts=$(check_rows "$TS_DB" ts_sql)
  echo "database $TS_DB restored: $counts (counts match)"
fi

# The directory, while Keycloak is stopped: it starts on the accounts it knows, with the ids of its restored database.
if [ "$restore_directory" = yes ]; then
  ad_replace "$ad_copy" || exit 1
  ad_bind_ensure || exit 1
fi

# The restored Keycloak database keeps the administrator password of the backup: the Secret must say the same.
python3 -I -c 'import json, sys
read = lambda p: open(p, encoding="utf-8").read()
json.dump({"stringData": {"KC_BOOTSTRAP_ADMIN_USERNAME": read(sys.argv[1]), "KC_BOOTSTRAP_ADMIN_PASSWORD": read(sys.argv[2])}},
          sys.stdout)' "$work/data/keycloak-admin-user" "$work/data/keycloak-admin-password" >"$work/patch.json"
kubectl -n "$NS" patch secret keycloak-secrets --type merge --patch-file "$work/patch.json" >/dev/null

replacing=no
start_writers
for app in "${!replicas[@]}"; do
  kubectl -n "$NS" rollout status "$(workload_kind "$app")/$app" --timeout=10m >/dev/null
  echo "started $app"
done

# The restored realm is the one of the backup: it carries the bind password of the directory (SVC_KEYCLOAK) and the client
# secrets of the cluster it was taken from. The Job of the deployment applies the realm file again with the Secrets of
# this cluster (YAW-355), as a new Job: what the finished one carries (selector, controller labels, status) is dropped.
if [ -n "${owners[keycloak]:-}" ]; then
  # RESET_STAFF_ACCOUNTS=1, and the directory is not the one of the backup: Keycloak cannot list users until the accounts
  # it imported from the old directory are gone, so they go before the realm is applied.
  if [ "$reset_staff" = yes ]; then
    kc_remove_imported_users "yawar-$ENVIRONMENT" || {
      echo "the staff accounts of the old directory could not be removed from Keycloak (User federation > yawar-ad > Remove" \
        "imported users does the same); run the restore again" >&2
      exit 1
    }
    echo "staff accounts removed from Keycloak: $staff_total (RESET_STAFF_ACCOUNTS=1); they are created again, with new ids, at" \
      "their next sign-in"
  fi
  kubectl -n "$NS" get job keycloak-config --ignore-not-found -o json >"$work/job.json"
  if [ -s "$work/job.json" ]; then
    python3 -I -c 'import json, sys
job = json.load(open(sys.argv[1], encoding="utf-8"))
generated = lambda key: key in ("controller-uid", "job-name") or key.startswith("batch.kubernetes.io/")
clean = lambda labels: {key: value for key, value in (labels or {}).items() if not generated(key)}
spec = job["spec"]
spec.pop("selector", None)
template = spec["template"]
template["metadata"] = {"labels": clean(template.get("metadata", {}).get("labels"))}
json.dump({"apiVersion": "batch/v1", "kind": "Job",
           "metadata": {"name": job["metadata"]["name"], "labels": clean(job["metadata"].get("labels"))},
           "spec": spec}, open(sys.argv[2], "w", encoding="utf-8"))' "$work/job.json" "$work/realm-job.json"
    kubectl -n "$NS" replace --force -f "$work/realm-job.json" >/dev/null
    kubectl -n "$NS" wait --for=condition=complete job/keycloak-config --timeout=15m >/dev/null || {
      echo "the realm could not be applied again after the restore, so Keycloak may still hold the directory bind password" \
        "and the client secrets of the backup: see kubectl -n $NS logs job/keycloak-config, then run the restore again" >&2
      exit 1
    }
    echo "keycloak: realm applied again with the Secrets of this cluster (directory bind password, client secrets)"
  else
    echo "WARNING: this cluster has no Job keycloak-config, so the realm was not applied again: deploy the environment again" \
      "to set the directory bind password and the client secrets of this cluster" >&2
  fi
fi

if [ -s "$work/data/n8n-workflows.json" ] && [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; then
  kubectl -n "$NS" exec -i n8n-0 -c n8n -- sh -c \
    'cat >/tmp/yawar-workflows.json && n8n import:workflow --input=/tmp/yawar-workflows.json >/dev/null 2>&1; s=$?; rm -f /tmp/yawar-workflows.json; exit $s' \
    <"$work/data/n8n-workflows.json" || { echo "the n8n workflows could not be imported" >&2; exit 1; }
  # Its start script publishes the workflow of the repository again.
  kubectl -n "$NS" rollout restart statefulset/n8n >/dev/null
  echo "n8n: workflows imported"
fi

# The cluster has its data: a deployment does not restore over it (node-data-state.sh, YAW-364).
data_origin_set "backup:$OBJECT" || echo "WARNING: the origin of the data could not be recorded in the ConfigMap yawar-data" >&2

# ms-donors says at start-up whether its key reads the stored blood types (BloodTypeKeyCheck).
line=""
for _ in $(seq 1 "${CHECK_ATTEMPTS:-12}"); do
  line=$(kubectl -n "$NS" logs deployment/ms-donors --tail=2000 2>/dev/null | grep -o 'blood type key check[^"]*' | tail -1 || true)
  [ -n "$line" ] && break
  sleep 5
done
case $line in
  *FAILED*) echo "$line: the key of this environment is not the one of the backup" >&2; exit 1 ;;
  "") echo "WARNING: ms-donors did not report the blood type key check: read a blood type through the API" >&2 ;;
  *) echo "$line" ;;
esac
