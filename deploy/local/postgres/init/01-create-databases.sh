#!/bin/sh
# Runs once, on the first start of an empty PostgreSQL volume.
# Database per service (RD-01): each service gets its own database and owner role.
set -eu

create_db() {
  db="$1"; user="$2"; password="$3"
  psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname postgres \
    -v db="$db" -v usr="$user" -v pwd="$password" <<'SQL'
SELECT format('CREATE ROLE %I LOGIN PASSWORD %L', :'usr', :'pwd')
WHERE NOT EXISTS (SELECT 1 FROM pg_roles WHERE rolname = :'usr') \gexec
SELECT format('CREATE DATABASE %I OWNER %I', :'db', :'usr')
WHERE NOT EXISTS (SELECT 1 FROM pg_database WHERE datname = :'db') \gexec
SELECT format('REVOKE ALL ON DATABASE %I FROM PUBLIC', :'db') \gexec
SQL
  echo "database $db ready (owner $user)"
}

create_db "$DONORS_DB_NAME" "$DONORS_DB_USER" "$DONORS_DB_PASSWORD"
# ms-appointments (YAW-237). Skipped without a password: an .env or a Secret created before it has none.
if [ -n "${APPOINTMENTS_DB_PASSWORD:-}" ]; then
  create_db "${APPOINTMENTS_DB_NAME:-appointments_db}" "${APPOINTMENTS_DB_USER:-appointments_app}" "$APPOINTMENTS_DB_PASSWORD"
else
  echo "appointments_db skipped: APPOINTMENTS_DB_PASSWORD is not set"
fi
# ms-inventory. Skipped without a password, for the same reason.
if [ -n "${INVENTORY_DB_PASSWORD:-}" ]; then
  create_db "${INVENTORY_DB_NAME:-inventory_db}" "${INVENTORY_DB_USER:-inventory_app}" "$INVENTORY_DB_PASSWORD"
else
  echo "inventory_db skipped: INVENTORY_DB_PASSWORD is not set"
fi
# ms-distribution. Skipped without a password, for the same reason.
if [ -n "${DISTRIBUTION_DB_PASSWORD:-}" ]; then
  create_db "${DISTRIBUTION_DB_NAME:-distribution_db}" "${DISTRIBUTION_DB_USER:-distribution_app}" "$DISTRIBUTION_DB_PASSWORD"
else
  echo "distribution_db skipped: DISTRIBUTION_DB_PASSWORD is not set"
fi
# ms-traceability. Skipped without a password, for the same reason.
if [ -n "${TRACEABILITY_DB_PASSWORD:-}" ]; then
  create_db "${TRACEABILITY_DB_NAME:-traceability_db}" "${TRACEABILITY_DB_USER:-traceability_app}" "$TRACEABILITY_DB_PASSWORD"
else
  echo "traceability_db skipped: TRACEABILITY_DB_PASSWORD is not set"
fi
# ms-notifications. Skipped without a password, for the same reason.
if [ -n "${NOTIFICATIONS_DB_PASSWORD:-}" ]; then
  create_db "${NOTIFICATIONS_DB_NAME:-notifications_db}" "${NOTIFICATIONS_DB_USER:-notifications_app}" "$NOTIFICATIONS_DB_PASSWORD"
else
  echo "notifications_db skipped: NOTIFICATIONS_DB_PASSWORD is not set"
fi
create_db "$KEYCLOAK_DB_NAME" "$KEYCLOAK_DB_USER" "$KEYCLOAK_DB_PASSWORD"
