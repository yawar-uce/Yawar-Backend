#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root), before an environment is backed up and destroyed (YAW-363).
#
#   stop    closes the ways in: the workloads that bring new work from outside (the API gateway, the web, the simulator
#           and the MQTT broker of the sensors) get no replicas. The services behind them keep running, so that they
#           finish what is on its way: it waits until every RabbitMQ queue of the environment is empty and no Kafka
#           consumer group is behind. If that does not happen in DRAIN_TIMEOUT_S, or a broker cannot be asked, it starts
#           everything again and fails: nothing may be backed up or destroyed then.
#   start   gives the ways in the replicas they had (kept in an annotation), after a shutdown that did not finish.
#
# Not waited for: events still in the outbox of a service (they are in its database, so in the backup, and are
# published after the restore) and dead-letter queues (they never empty by themselves; their messages are not in the
# backup and it says how many there are).
#
# Env: ENVIRONMENT (qa|production), ACTION (stop|start), SRC_DIR, ENTRY_POINTS (names, default below),
#      DRAIN_TIMEOUT_S (600), POLL_S (10)
set -euo pipefail
: "${ENVIRONMENT:?}" "${ACTION:?}"
case $ACTION in stop | start) ;; *) echo "usage: ENVIRONMENT=qa|production ACTION=stop|start" >&2; exit 2 ;; esac
export PATH=$PATH:/snap/bin
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"

entries=${ENTRY_POINTS:-api-gateway web coldchain-simulator mosquitto}
annotation=yawar.io/replicas-before-down
timeout=${DRAIN_TIMEOUT_S:-600}
poll=${POLL_S:-10}

# each <function>: calls it with <kind> <name> <replicas> <saved replicas> for every way in that this environment has.
each() {
  local name kind found
  for name in $entries; do
    for kind in deployment statefulset; do
      found=$(kubectl -n "$NS" get "$kind" "$name" --ignore-not-found \
        -o 'jsonpath={.spec.replicas}|{.metadata.annotations.yawar\.io/replicas-before-down}') || return 1
      [ -n "${found%%|*}" ] || continue
      "$1" "$kind" "$name" "${found%%|*}" "${found#*|}" || return 1
      break
    done
  done
}
close_one() {
  # A second run finds no replicas: what the first one saved stays.
  if [ -z "$4" ]; then kubectl -n "$NS" annotate "$1" "$2" "$annotation=$3" --overwrite >/dev/null || return 1; fi
  kubectl -n "$NS" scale "$1" "$2" --replicas=0 >/dev/null || return 1
  echo "closed $2 (it had ${4:-$3} replicas)"
}
open_one() {
  [ -n "$4" ] || return 0
  kubectl -n "$NS" scale "$1" "$2" "--replicas=$4" >/dev/null || return 1
  kubectl -n "$NS" annotate "$1" "$2" "$annotation-" >/dev/null || return 1
  echo "started $2 again ($4 replicas)"
}

if [ "$ACTION" = start ]; then
  each open_one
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

each close_one
deadline=$((SECONDS + timeout))
while :; do
  state=$(pending)
  dead_letters=$(sed -n 's/^dead-letters //p' <<<"$state")
  left=$(grep -v '^dead-letters ' <<<"$state" || true)
  [ -n "$left" ] || break
  if [ "$SECONDS" -ge "$deadline" ]; then
    {
      echo "the brokers did not drain in $timeout s:"
      echo "$left"
    } >&2
    each open_one || echo "WARNING: a way in could not be started again: ACTION=start does it" >&2
    echo "everything was started again; nothing was backed up or destroyed" >&2
    exit 1
  fi
  sleep "$poll"
done
echo "drained: the RabbitMQ queues are empty and no Kafka consumer group is behind"
if [ "${dead_letters:-0}" -gt 0 ]; then
  echo "::warning::$dead_letters messages in dead-letter queues of $ENVIRONMENT: they are not in the backup and are lost with the environment."
fi
