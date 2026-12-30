#!/bin/sh
# Entrypoint of the clickhouse service (YAW-417): refuses to start without an account of its own and its password, then
# runs the image's own entrypoint.
#
# Why before the image's entrypoint: with CLICKHOUSE_USER set, the image removes the account `default` and creates that
# one with the password it is given, also when the password is empty. And with nothing set it keeps `default`. Refusing
# here leaves the data directory untouched. The account `default` is never the one of the service.
set -eu

if [ -z "${CLICKHOUSE_USER:-}" ] || [ "${CLICKHOUSE_USER}" = default ]; then
  echo "error: CLICKHOUSE_USER must be an account of its own, not empty and not 'default' (ANALYTICS_DB_USER in deploy/local/.env)." >&2
  echo "ClickHouse is not started: its data directory was not touched." >&2
  exit 64
fi
if [ -z "${CLICKHOUSE_PASSWORD:-}" ]; then
  echo "error: CLICKHOUSE_PASSWORD is empty. Set ANALYTICS_DB_PASSWORD in deploy/local/.env (see .env.example)." >&2
  echo "ClickHouse is not started: its data directory was not touched." >&2
  exit 64
fi

exec "${CLICKHOUSE_IMAGE_ENTRYPOINT:-/entrypoint.sh}" "$@"
