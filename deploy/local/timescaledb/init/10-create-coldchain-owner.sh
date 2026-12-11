#!/bin/sh
# Runs once, on the first start of an empty TimescaleDB volume (docker-entrypoint-initdb.d, after the image's own
# scripts). The image has already created POSTGRES_DB (coldchain_db) with the timescaledb extension installed in it, as
# the superuser. This script adds the owner role of ms-cold-chain, which is not a superuser: Flyway runs as this role
# and its CREATE EXTENSION IF NOT EXISTS finds the extension and does nothing.
set -eu
: "${COLDCHAIN_DB_PASSWORD:?COLDCHAIN_DB_PASSWORD is required (deploy/local/.env, see .env.example)}"

psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v db="$POSTGRES_DB" -v usr="$COLDCHAIN_DB_USER" -v pwd="$COLDCHAIN_DB_PASSWORD" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'usr', :'pwd')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'usr') \gexec
SELECT format('ALTER DATABASE %I OWNER TO %I', :'db', :'usr') \gexec
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'db') \gexec
SQL
echo "database $POSTGRES_DB ready (owner $COLDCHAIN_DB_USER)"
