#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root), before an environment is backed up and destroyed (YAW-363, YAW-364).
#
#   stop            closes the ways in: the workloads that bring new work from outside (the API gateway, the web, the
#                   simulator and the MQTT broker of the sensors) get no replicas. The services behind them keep running,
#                   so that they finish what is on its way: it waits until every RabbitMQ queue of the environment is
#                   empty and no Kafka consumer group is behind. If that does not happen in DRAIN_TIMEOUT_S, or a broker
#                   cannot be asked, it starts everything again and fails: nothing may be backed up or destroyed then.
#                   It prints "data-state: <origin>" first: where the data of the cluster came from (YAW-365).
#   stop-services   after the drain and before the backup: the microservices (the Deployments ms-*) and n8n get no
#                   replicas, so nothing writes while the databases are dumped. The workflows of n8n are exported first,
#                   to a file of the node that the backup takes (n8n cannot export once it is stopped). Then the brokers
#                   are asked once more: if work arrived meanwhile, everything is started again and it fails.
#   start           gives the services and the ways in the replicas they had (kept in an annotation), the services
#                   first, after a shutdown that did not finish.
#
# Not waited for: events still in the outbox of a service (they are in its database, so in the backup, and are
# published after the restore) and dead-letter queues (they never empty by themselves; their messages are not in the
# backup and it says how many there are).
#
# Env: ENVIRONMENT (qa|production), ACTION (stop|stop-services|start), SRC_DIR, ENTRY_POINTS (names, default below),
#      DRAIN_TIMEOUT_S (600), POLL_S (10), N8N_EXPORT_FILE (/run/yawar/n8n-workflows.json, as in node-db-backup.sh)
set -euo pipefail
: "${ENVIRONMENT:?}" "${ACTION:?}"
case $ACTION in stop | stop-services | start) ;; *) echo "usage: ENVIRONMENT=qa|production ACTION=stop|stop-services|start" >&2; exit 2 ;; esac
export PATH=$PATH:/snap/bin
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"

read -ra entries <<<"${ENTRY_POINTS:-api-gateway web coldchain-simulator mosquitto}"
annotation=yawar.io/replicas-before-down
timeout=${DRAIN_TIMEOUT_S:-600}
poll=${POLL_S:-10}
n8n_export=${N8N_EXPORT_FILE:-/run/yawar/n8n-workflows.json}

# The services that write: every microservice of the environment, and n8n.
services() {
  kubectl -n "$NS" get deployment -o name | sed -n 's|^deployment[^/]*/\(ms-.*\)$|\1|p'
  echo n8n
}

# each <function> <name>...: calls it with <kind> <name> <replicas> <saved replicas> for every workload that exists.
each() {
  local fn=$1 name kind found
  shift
  for name in "$@"; do
    for kind in deployment statefulset; do
      found=$(kubectl -n "$NS" get "$kind" "$name" --ignore-not-found \
        -o 'jsonpath={.spec.replicas}|{.metadata.annotations.yawar\.io/replicas-before-down}') || return 1
      [ -n "${found%%|*}" ] || continue
      "$fn" "$kind" "$name" "${found%%|*}" "${found#*|}" || return 1
      break
    done
  done
}
close_one() {
  # A second run finds no replicas: what the first one saved stays.
  if [ -z "$4" ]; then kubectl -n "$NS" annotate "$1" "$2" "$annotation=$3" --overwrite >/dev/null || return 1; fi
  kubectl -n "$NS" scale "$1" "$2" --replicas=0 >/dev/null || return 1
  echo "stopped $2 (it had ${4:-$3} replicas)"
}
open_one() {
  [ -n "$4" ] || return 0
  kubectl -n "$NS" scale "$1" "$2" "--replicas=$4" >/dev/null || return 1
  kubectl -n "$NS" annotate "$1" "$2" "$annotation-" >/dev/null || return 1
  echo "started $2 again ($4 replicas)"
}
# The services first: the ways in open onto services that run.
start_all() {
  local names
  mapfile -t names < <(services)
  each open_one "${names[@]}" && each open_one "${entries[@]}"
}

if [ "$ACTION" = start ]; then
  start_all
  exit 0
fi

# Prints what is still on its way, one line each; nothing when the brokers are drained. A broker that cannot be asked
# is a line too: no answer is never taken as "empty". One more line, "dead-letters <n>", counts what waits in the
# dead-letter queues.
pending() {
  local queues groups
  if queues=$(kubectl -n "$NS" exec statefulset/rabbitmq -- rabbitmqctl -q list_queues -p "$NS" name messages --no-table-headers 2>/dev/null); then
    awk '$NF ~ /^[0-9]+$/ && $NF > 0 && $1 !~ /\.dlq$/ { printf "queue %s: %d messages\n", $1, $NF }
      $NF ~ /^[0-9]+$/ && $1 ~ /\.dlq$/ { dead += $NF } END { printf "dead-letters %d\n", dead }' <<<"$queues"
  else
    echo "RabbitMQ could not be asked for its queues"
  fi
  [ -n "$(kubectl -n "$NS" get statefulset kafka --ignore-not-found -o name)" ] || return 0
  if groups=$(kubectl -n "$NS" exec statefulset/kafka -- /opt/kafka/bin/kafka-consumer-groups.sh \
    --bootstrap-server localhost:9092 --describe --all-groups 2>/dev/null); then
    # The column LAG is found in the header; "-" is a partition nobody has read from yet.
    awk '$1 == "GROUP" { for (i = 1; i <= NF; i++) if ($i == "LAG") lag = i; next }
      lag && $lag ~ /^[0-9]+$/ && $lag > 0 { printf "group %s, topic %s: lag %d\n", $1, $2, $lag }' <<<"$groups"
  else
    echo "Kafka could not be asked for its consumer groups"
  fi
}
give_up() { # <what happened>: what is left is in $left
  {
    echo "$1"
    echo "$left"
  } >&2
  start_all || echo "WARNING: not everything could be started again: ACTION=start does it" >&2
  echo "everything was started again; nothing was backed up or destroyed" >&2
  exit 1
}

if [ "$ACTION" = stop-services ]; then
  mapfile -t names < <(services)
  # n8n exports its workflows only while it runs; the backup comes after it stops.
  if [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; then
    (umask 077 && mkdir -p "$(dirname "$n8n_export")")
    (umask 077 && kubectl -n "$NS" exec n8n-0 -c n8n -- sh -c \
      'n8n export:workflow --all --output=/tmp/yawar-workflows.json >/dev/null 2>&1 && cat /tmp/yawar-workflows.json; s=$?; rm -f /tmp/yawar-workflows.json; exit $s' \
      >"$n8n_export") || { rm -f "$n8n_export"; left="n8n"; give_up "the workflows of n8n could not be exported before it stops:"; }
    echo "n8n: workflows exported for the backup"
  fi
  each close_one "${names[@]}"
  state=$(pending)
  left=$(grep -v '^dead-letters ' <<<"$state" || true)
  [ -z "$left" ] || give_up "work arrived between the drain and the stop of the services:"
  echo "stopped: the microservices and n8n; the brokers are still empty"
  exit 0
fi

# Where the data of this cluster came from (the ConfigMap yawar-data, YAW-364), for whoever shuts it down: make env-down
# prints this line.
origin=$(data_origin 2>/dev/null || true)
echo "data-state: ${origin:-not recorded}"

each close_one "${entries[@]}"
deadline=$((SECONDS + timeout))
while :; do
  state=$(pending)
  dead_letters=$(sed -n 's/^dead-letters //p' <<<"$state")
  left=$(grep -v '^dead-letters ' <<<"$state" || true)
  [ -n "$left" ] || break
  [ "$SECONDS" -lt "$deadline" ] || give_up "the brokers did not drain in $timeout s:"
  sleep "$poll"
done
echo "drained: the RabbitMQ queues are empty and no Kafka consumer group is behind"
if [ "${dead_letters:-0}" -gt 0 ]; then
  echo "::warning::$dead_letters messages in dead-letter queues of $ENVIRONMENT: they are not in the backup and are lost with the environment."
fi
