#!/bin/sh
# Creates (or updates) the READ-ONLY role of the Grafana dashboard of the cold chain (YAW-244, ADR-049). Idempotent: run it
# whenever the database may have changed, as the superuser, AFTER ms-cold-chain has created its tables (Flyway), because the
# grants name them.
#
#   compose: the one-shot service coldchain-grafana-reader (profile coldchain-grafana)
#   Kubernetes: the post-install Job of the chart when observability.coldChain.enabled
#
# Environment: GRAFANA_DB_PASSWORD (required; never in the repository), PGHOST / PGPORT / PGUSER / PGPASSWORD (the
# superuser, as libpq reads them), PGDATABASE (default coldchain_db). Needs psql 15 or later (\getenv).
#
# What the role can do: connect, read fridge, fridge_last_reading, excursion, reading and reading_5min. Nothing else: no
# write, no DDL, not the outbox or the inbox. Its sessions are read-only, end statements after 10 s and are limited to 5.
# It is not part of the Flyway migrations on purpose: a migration cannot carry a password.
#
# The password never travels on a command line (it would show in the process list): psql reads it from its own environment
# with \getenv. It does travel inside ALTER ROLE, and PostgreSQL logs the text of a statement that fails
# (log_min_error_statement). The same defence as files/rds/bootstrap-databases.sh: the session first sets
# log_min_error_statement = panic and log_statement = none, so a failing statement is not logged, and VERBOSITY terse, so
# psql does not echo the statement either. All changes run in one transaction: the role is either fully set up or untouched.
set -eu

: "${GRAFANA_DB_PASSWORD:?set GRAFANA_DB_PASSWORD}"
db="${PGDATABASE:-coldchain_db}"

psql -v ON_ERROR_STOP=1 --no-psqlrc --dbname "$db" -v db="$db" <<'SQL'
\set VERBOSITY terse
\set ON_ERROR_STOP off
SET log_min_error_statement = panic;
SET log_statement = none;
SET log_min_duration_statement = -1;
\set ON_ERROR_STOP on
SELECT current_setting('log_min_error_statement') = 'panic' AND current_setting('log_statement') = 'none'
       AND current_setting('log_min_duration_statement') = '-1' AS guarded \gset
\if :guarded
\else
\echo error: this role cannot set log_min_error_statement, log_statement and log_min_duration_statement
\echo the statement that carries the password could be logged: refusing to run it
DO $$ BEGIN RAISE EXCEPTION 'logging guard not set; run the script as a superuser'; END $$;
\endif
\getenv pwd GRAFANA_DB_PASSWORD
BEGIN;
SELECT 'CREATE ROLE grafana_reader LOGIN'
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = 'grafana_reader') \gexec
SELECT format('ALTER ROLE grafana_reader WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE NOREPLICATION NOBYPASSRLS CONNECTION LIMIT 5 PASSWORD %L', :'pwd') \gexec
ALTER ROLE grafana_reader SET default_transaction_read_only = on;
ALTER ROLE grafana_reader SET statement_timeout = '10s';
ALTER ROLE grafana_reader SET idle_in_transaction_session_timeout = '30s';
-- The database was created with REVOKE ALL ... FROM PUBLIC: connecting has to be granted.
GRANT CONNECT ON DATABASE :"db" TO grafana_reader;
GRANT USAGE ON SCHEMA public TO grafana_reader;
-- Start from nothing so that a re-run also removes what an older version granted, then give exactly the dashboard's tables.
REVOKE ALL ON ALL TABLES IN SCHEMA public FROM grafana_reader;
GRANT SELECT ON fridge, fridge_last_reading, excursion, reading, reading_5min TO grafana_reader;
COMMIT;
SQL
echo "role grafana_reader ready in $db (read-only: fridge, fridge_last_reading, excursion, reading, reading_5min)"
