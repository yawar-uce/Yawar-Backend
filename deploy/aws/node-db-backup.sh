#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root): dumps every database of the PostgreSQL of the environment, the cold-chain
# database of TimescaleDB (YAW-357), the directory of Samba AD (YAW-359; it is stopped for about a minute while its
# volume is copied), the n8n workflows and the Keycloak administrator into one archive, encrypts it with
# the passphrase of an SSM SecureString and uploads it to the private bucket (YAW-245). Only encrypted data leaves the
# node; no data is printed.
#
# Archive: rows.tsv (database, table, rows), db/<database>.dump, timescale/coldchain_db.dump and timescale/version (only
# where the cold chain runs), tls/<secret>.json (the certificate of the public host, YAW-358), directory/samba.tar and
# directory/accounts (the data volume of Samba AD and the number and digest of its accounts, YAW-359),
# n8n-workflows.json, keycloak-admin-user, keycloak-admin-password.
#
# Env: ENVIRONMENT (qa|production), BUCKET, OBJECT, PASSPHRASE_PARAMETER, SRC_DIR,
#      DB_MODE (in-cluster | rds, default in-cluster: with rds the dumps are made by a Pod inside the cluster against the
#      RDS endpoint, one pg_dump -Fc per database; the instance is private and pg_dumpall does not work on RDS),
#      N8N_EXPORT_FILE (/run/yawar/n8n-workflows.json: the workflows that the shutdown exported before it stopped n8n,
#      node-quiesce.sh; taken when n8n does not run, and removed)
set -euo pipefail
export PATH=$PATH:/snap/bin
: "${ENVIRONMENT:?}" "${BUCKET:?}" "${OBJECT:?}" "${PASSPHRASE_PARAMETER:?}"
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
work=$(mktemp -d)
trap 'ad_resume; db_tools_stop; rm -rf "$work"' EXIT
db_tools_start
mkdir -m 700 "$work/gnupg" "$work/data" "$work/data/db"

# The superuser of the cluster (in-cluster) or the master user of RDS, from the environment of the container.
pg() { pg_exec "$1"; } # <command using $POSTGRES_USER>, stdin passed through

# shellcheck disable=SC2016 # expanded inside the container
databases=$(pg 'psql -U "$POSTGRES_USER" -d postgres -tAc "select datname from pg_database where not datistemplate and datname <> '\''postgres'\'' order by 1"' </dev/null |
  { grep -vx rdsadmin || true; }) # rdsadmin is the internal database of RDS
[ -n "$databases" ] || { echo "no database found" >&2; exit 1; }

: >"$work/data/rows.tsv"
for db in $databases; do
  [[ $db =~ ^[a-z0-9_]+$ ]] || { echo "unexpected database name" >&2; exit 1; }
  # A failed dump ends the backup here: nothing is encrypted or uploaded, and the EXIT trap removes what was written.
  pg "pg_dump -U \"\$POSTGRES_USER\" -Fc $db" </dev/null >"$work/data/db/$db.dump" ||
    { echo "database $db could not be dumped: no backup was made" >&2; exit 1; }
  # Rows of each table counted in the dump itself, so they match it exactly although the services keep running.
  pg 'pg_restore --data-only -f -' <"$work/data/db/$db.dump" |
    awk -v db="$db" '/^COPY .* FROM stdin;$/ { table = $2; n = 0; copying = 1; next }
      copying && $0 == "\\." { printf "%s\t%s\t%d\n", db, table, n; copying = 0; next }
      copying { n++ }' >>"$work/data/rows.tsv"
  echo "database $db: $(awk -F'\t' -v db="$db" '$1 == db { t++; r += $3 } END { printf "%d tables, %d rows", t, r }' "$work/data/rows.tsv")"
done

# The cold-chain database, with the procedure TimescaleDB documents for pg_dump: one custom-format dump of the whole
# database (hypertables, chunks, compressed data, continuous aggregates and the catalog of the extension), to be restored
# into the same TimescaleDB version, which is recorded. ms-cold-chain keeps writing meanwhile, so the dump and the row
# counts are taken in one snapshot: psql holds the transaction, pg_dump joins it with --snapshot and count(*) runs in it
# (a hypertable counts as a whole, whatever its chunks are). The dump goes to stdout and the counts to stderr.
if ts_present; then
  mkdir -m 700 "$work/data/timescale"
  # shellcheck disable=SC2016 # expanded inside the container
  ts_exec 'psql -X -U "$POSTGRES_USER" -d '"$TS_DB"' -tAc "select extversion from pg_extension where extname = '\''timescaledb'\''"' \
    </dev/null >"$work/data/timescale/version"
  ts_version=$(cat "$work/data/timescale/version")
  [[ $ts_version =~ ^[0-9][0-9A-Za-z.+-]*$ ]] || { echo "the TimescaleDB version of $TS_DB could not be read" >&2; exit 1; }
  # shellcheck disable=SC2016 # expanded inside the container
  if ! ts_exec 'psql -X -q -v ON_ERROR_STOP=1 -U "$POSTGRES_USER" -d '"$TS_DB"' -tA' \
    >"$work/data/timescale/$TS_DB.dump" 2>"$work/ts-counts" <<'SQL'; then
begin transaction isolation level repeatable read, read only;
select pg_export_snapshot() as snapshot, current_database() as database \gset
\setenv YAWAR_SNAPSHOT :snapshot
\setenv YAWAR_DATABASE :database
\! pg_dump -U "$POSTGRES_USER" -Fc --snapshot="$YAWAR_SNAPSHOT" "$YAWAR_DATABASE"
\if :SHELL_ERROR
  \warn pg_dump failed
  select 1 / 0;
\endif
\o /dev/stderr
select format('select %L, count(*) from %I.%I', format('%I.%I', n.nspname, c.relname), n.nspname, c.relname)
from pg_class c join pg_namespace n on n.oid = c.relnamespace
where c.relkind in ('r', 'p') and n.nspname not in ('pg_catalog', 'information_schema')
  and n.nspname !~ '^(_timescaledb_|timescaledb_|pg_toast|pg_temp)'
order by 1 \gexec
commit;
SQL
    grep -v '|[0-9]*$' "$work/ts-counts" | tail -5 >&2 || true # messages only, never rows
    echo "database $TS_DB (cold chain) could not be dumped: no backup was made" >&2
    exit 1
  fi
  [ -s "$work/data/timescale/$TS_DB.dump" ] || { echo "the dump of the cold-chain database is empty" >&2; exit 1; }
  awk -F'|' -v db="$TS_DB" 'NF == 2 && $2 ~ /^[0-9]+$/ { printf "%s\t%s\t%d\n", db, $1, $2 }' "$work/ts-counts" >>"$work/data/rows.tsv"
  echo "database $TS_DB (TimescaleDB $ts_version): $(awk -F'\t' -v db="$TS_DB" '$1 == db { t++; r += $3 } END { printf "%d tables, %d rows", t, r }' "$work/data/rows.tsv")"
else
  echo "cold chain: no TimescaleDB in this environment, nothing to dump"
fi

# The certificate of the public host: the Secret of every Ingress with TLS, so that a recreated environment does not ask
# Let's Encrypt for a new one (YAW-358). Its key is inside the encrypted archive only.
mkdir -m 700 "$work/data/tls"
tls_saved=0
for name in $(tls_secret_names); do
  [[ $name =~ ^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]] || { echo "unexpected TLS Secret name" >&2; exit 1; }
  if tls_save "$name" "$work/data/tls/$name.json"; then
    tls_saved=$((tls_saved + 1))
    echo "tls: certificate Secret $name saved"
  else
    echo "tls: the Secret $name holds no certificate yet, nothing to save"
  fi
done
[ "$tls_saved" -gt 0 ] || echo "tls: this environment serves no certificate, nothing to save"

# The directory: the staff accounts with their object ids (Keycloak knows them by these), passwords and groups, so that a
# recreated environment gets the same people back (YAW-359). After the databases: Keycloak was dumped with the ids that
# this directory has.
if ad_present; then
  ad_backup "$work/data/directory" || { echo "the directory could not be copied: no backup was made" >&2; exit 1; }
else
  echo "directory: no Samba AD in this environment, nothing to copy"
fi

# n8n keeps its data in its own volume: the workflows are exported (its credentials come from the deployment).
if [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; then
  kubectl -n "$NS" exec n8n-0 -c n8n -- sh -c \
    'n8n export:workflow --all --output=/tmp/yawar-workflows.json >/dev/null 2>&1 && cat /tmp/yawar-workflows.json; s=$?; rm -f /tmp/yawar-workflows.json; exit $s' \
    >"$work/data/n8n-workflows.json" || { echo "the n8n workflows could not be exported" >&2; exit 1; }
  echo "n8n: workflows exported"
elif [ -s "${N8N_EXPORT_FILE:-/run/yawar/n8n-workflows.json}" ]; then
  # The shutdown stopped n8n after exporting them (node-quiesce.sh, YAW-364).
  cp "${N8N_EXPORT_FILE:-/run/yawar/n8n-workflows.json}" "$work/data/n8n-workflows.json"
  rm -f "${N8N_EXPORT_FILE:-/run/yawar/n8n-workflows.json}"
  echo "n8n: workflows exported before it was stopped"
else
  echo "n8n: not running in this environment, nothing to export"
fi

# The restored Keycloak database keeps its administrator password: it travels with it.
secret keycloak-secrets KC_BOOTSTRAP_ADMIN_USERNAME >"$work/data/keycloak-admin-user"
secret keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD >"$work/data/keycloak-admin-password"

passphrase=$(aws ssm get-parameter --name "$PASSPHRASE_PARAMETER" --with-decryption --query Parameter.Value --output text)
tar -C "$work/data" -cf - . |
  GNUPGHOME="$work/gnupg" gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --symmetric --cipher-algo AES256 \
    --output "$work/backup.tar.gpg" 3<<<"$passphrase"
unset passphrase
GNUPGHOME="$work/gnupg" gpgconf --kill all >/dev/null 2>&1 || true

aws s3 cp --only-show-errors "$work/backup.tar.gpg" "s3://$BUCKET/$OBJECT"
echo "SHA256 $(sha256sum "$work/backup.tar.gpg" | cut -d' ' -f1)"
