#!/bin/sh
# Starts RabbitMQ with the image's normal entrypoint and, once the node is up,
# creates the Yawar vhosts ($YAWAR_VHOSTS) with quorum as the default queue type and grants the
# default user access to them; then loads the definitions file $YAWAR_DEFINITIONS, if set (queues
# and bindings the chart needs). Idempotent: safe on every restart, also fixes vhosts created earlier.
set -eu

# rabbitmqctl must run as the rabbitmq user: run as root on a fresh volume it would create
# /var/lib/rabbitmq/.erlang.cookie owned by root, and the server (rabbitmq user) could not read it (eacces).
ctl() {
  if [ "$(id -u)" = "0" ]; then HOME=/var/lib/rabbitmq su-exec rabbitmq rabbitmqctl "$@"; else rabbitmqctl "$@"; fi
}

(
  # Bounded (about 120 s): the broker itself keeps running if the vhosts cannot be prepared.
  tries=0
  until ctl -q await_startup >/dev/null 2>&1; do
    tries=$((tries + 1))
    if [ "$tries" -ge 60 ]; then
      echo "yawar: RabbitMQ did not report startup within 120 s; vhosts NOT created (restart the container to retry)" >&2
      exit 0
    fi
    sleep 2
  done
  for vhost in ${YAWAR_VHOSTS:-}; do
    ctl -q add_vhost "$vhost" >/dev/null 2>&1 || true
    ctl -q update_vhost_metadata "$vhost" --default-queue-type quorum
    ctl -q set_permissions -p "$vhost" "$RABBITMQ_DEFAULT_USER" '.*' '.*' '.*'
    echo "yawar: vhost $vhost ready"
  done
  if [ -n "${YAWAR_DEFINITIONS:-}" ]; then
    if ctl -q import_definitions "$YAWAR_DEFINITIONS"; then
      echo "yawar: definitions loaded"
    else
      echo "yawar: definitions NOT loaded from $YAWAR_DEFINITIONS (restart the container to retry)" >&2
    fi
  fi
) &

exec docker-entrypoint.sh rabbitmq-server
