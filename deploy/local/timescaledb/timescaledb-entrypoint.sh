#!/bin/sh
# Entrypoint of the timescaledb service (YAW-241): refuses to start without the two passwords, then runs the image's own
# entrypoint with the same arguments.
#
# Why before the image's entrypoint: the image refuses an empty POSTGRES_PASSWORD only on an EMPTY data directory, and its
# init scripts (10-create-coldchain-owner.sh, which needs COLDCHAIN_DB_PASSWORD) run only on that first start. With the
# owner password blank, initdb would run, the init script would fail, the container would restart, find the data directory,
# skip the init and come up healthy WITHOUT the role coldchain_app: a volume half-initialised for good. Refusing here
# leaves the data directory untouched, so fixing deploy/local/.env and starting again initialises it properly.
set -eu

for name in POSTGRES_PASSWORD COLDCHAIN_DB_PASSWORD; do
  eval "value=\${$name:-}"
  if [ -z "$value" ]; then
    echo "error: $name is empty. Set TIMESCALE_ADMIN_PASSWORD and COLDCHAIN_DB_PASSWORD in deploy/local/.env (see .env.example)." >&2
    echo "TimescaleDB is not started: its data directory was not touched." >&2
    exit 64
  fi
done

exec docker-entrypoint.sh "$@"
