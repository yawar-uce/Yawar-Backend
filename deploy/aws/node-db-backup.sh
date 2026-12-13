#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root): dumps every database of the PostgreSQL of the environment, the n8n
# workflows and the Keycloak administrator into one archive, encrypts it with the passphrase of an SSM SecureString and
# uploads it to the private bucket (YAW-245). Only encrypted data leaves the node; no data is printed.
#
# Env: ENVIRONMENT (qa|production), BUCKET, OBJECT, PASSPHRASE_PARAMETER, SRC_DIR,
#      DB_MODE (in-cluster | rds, default in-cluster: with rds the dumps are made by a Pod inside the cluster against the
#      RDS endpoint, one pg_dump -Fc per database; the instance is private and pg_dumpall does not work on RDS)
set -euo pipefail
export PATH=$PATH:/snap/bin
: "${ENVIRONMENT:?}" "${BUCKET:?}" "${OBJECT:?}" "${PASSPHRASE_PARAMETER:?}"
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
work=$(mktemp -d)
trap 'db_tools_stop; rm -rf "$work"' EXIT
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
  pg "pg_dump -U \"\$POSTGRES_USER\" -Fc $db" </dev/null >"$work/data/db/$db.dump"
  # Rows of each table counted in the dump itself, so they match it exactly although the services keep running.
  pg 'pg_restore --data-only -f -' <"$work/data/db/$db.dump" |
    awk -v db="$db" '/^COPY .* FROM stdin;$/ { table = $2; n = 0; copying = 1; next }
      copying && $0 == "\\." { printf "%s\t%s\t%d\n", db, table, n; copying = 0; next }
      copying { n++ }' >>"$work/data/rows.tsv"
  echo "database $db: $(awk -F'\t' -v db="$db" '$1 == db { t++; r += $3 } END { printf "%d tables, %d rows", t, r }' "$work/data/rows.tsv")"
done

# n8n keeps its data in its own volume: the workflows are exported (its credentials come from the deployment).
if [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; then
  kubectl -n "$NS" exec n8n-0 -c n8n -- sh -c \
    'n8n export:workflow --all --output=/tmp/yawar-workflows.json >/dev/null 2>&1 && cat /tmp/yawar-workflows.json; s=$?; rm -f /tmp/yawar-workflows.json; exit $s' \
    >"$work/data/n8n-workflows.json" || { echo "the n8n workflows could not be exported" >&2; exit 1; }
  echo "n8n: workflows exported"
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
