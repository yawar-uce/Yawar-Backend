#!/bin/sh
# Creates, on RDS, one database and one owner role per service (RD-01, ADR-050). Run by the Helm Job rds-bootstrap
# (pre-install and pre-upgrade hook) from inside the cluster with the master login of the Secret rds-master; Terraform
# cannot reach a private instance and must not hold the service passwords.
#
# Idempotent: a missing role or database is created, an existing role gets the password of its Secret again (the
# Secrets are the source of truth, so rotating one and deploying is enough). Nothing is dropped. No password is printed.
#
# The password travels inside CREATE ROLE / ALTER ROLE, and PostgreSQL logs the text of a statement that fails
# (log_min_error_statement). Chosen defence: every session first sets log_min_error_statement = panic and
# log_statement = none, so a failing statement is not logged; and VERBOSITY terse, so psql does not echo the statement
# either. A client-side SCRAM verifier was not chosen: it would need openssl and a PBKDF2 loop in the postgres image (not
# verifiable without running it), and the verifier would still be sensitive in the log. On RDS the master user is not a
# superuser: if it may not set those parameters the session warns and goes on without the guard (ADR-050, open items).
# Connection: PGHOST, PGPORT, PGSSLMODE, PGUSER, PGPASSWORD. Per service <PREFIX>_DB_NAME/_USER/_PASSWORD; a service
# without a password (a Secret created before it existed) is skipped.
set -eu

create_db() { # <PREFIX> <default database> <default role>
  prefix="$1"
  eval "db=\${${prefix}_DB_NAME:-$2}"
  eval "usr=\${${prefix}_DB_USER:-$3}"
  eval "pwd=\${${prefix}_DB_PASSWORD:-}"
  if [ -z "$pwd" ]; then
    echo "database $db skipped: ${prefix}_DB_PASSWORD is not set"
    return 0
  fi
  psql -v ON_ERROR_STOP=1 --no-psqlrc --dbname postgres -v db="$db" -v usr="$usr" -v pwd="$pwd" <<'SQL'
\set VERBOSITY terse
\set ON_ERROR_STOP off
SET log_min_error_statement = panic;
SET log_statement = none;
\set ON_ERROR_STOP on
SELECT current_setting('log_min_error_statement') = 'panic' AND current_setting('log_statement') = 'none' AS guarded \gset
\if :guarded
\else
\echo warning: this role may not set log_min_error_statement; a failing statement would be logged with its password
\endif
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'usr', :'pwd')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'usr') \gexec
SELECT format('ALTER ROLE %I WITH LOGIN PASSWORD %L', :'usr', :'pwd') \gexec
-- The master user is not a superuser on RDS: it must be able to SET ROLE to the owner to create the database.
SELECT format('GRANT %I TO %I', :'usr', current_user) \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'usr')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'db') \gexec
SQL
  echo "database $db ready (owner $usr)"
}

create_db DONORS donors_db donors_app
create_db APPOINTMENTS appointments_db appointments_app
create_db INVENTORY inventory_db inventory_app
create_db DISTRIBUTION distribution_db distribution_app
create_db TRACEABILITY traceability_db traceability_app
create_db NOTIFICATIONS notifications_db notifications_app
create_db KEYCLOAK keycloak keycloak
create_db N8N n8n n8n_app
