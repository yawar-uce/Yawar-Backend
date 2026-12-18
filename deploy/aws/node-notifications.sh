#!/usr/bin/env bash
# Runs on the control-plane node: the donor notifications of n8n (deploy/n8n/README.md).
#
#   check    the queue is bound to yawar.events and has one consumer, and the active workflow has the sender and the
#            recipient of the Secret (run after every deployment).
#   pause    qa: stops n8n while the tests of CI register test donors, so no workflow is active.
#   resume   qa: waits until ms-donors has published every DonorRegistered of its outbox, empties the queue, starts
#            n8n again and checks it. If the outbox does not drain in time, n8n stays stopped.
# Donors who register between pause and resume are not notified. A new deployment starts n8n too.
#
# Env: ENVIRONMENT (qa|production; pause and resume: qa only), ACTION (check|pause|resume), SRC_DIR,
#      DRAIN_TIMEOUT_S (900), CONSUMER_TIMEOUT_S (180), POLL_S (10)
set -euo pipefail
: "${ENVIRONMENT:?}" "${ACTION:?}"
case $ENVIRONMENT:$ACTION in
  qa:check | production:check | qa:pause | qa:resume) ;;
  *) echo "usage: ENVIRONMENT=qa ACTION=check|pause|resume, or ENVIRONMENT=production ACTION=check" >&2; exit 2 ;;
esac
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"

queue=n8n.donor-registered
key=donors.donor.registered
poll=${POLL_S:-10}

fail() { echo "donor notifications: $*" >&2; exit 1; }
broker() { kubectl -n "$NS" exec statefulset/rabbitmq -- rabbitmqctl -q "$@"; }
scale() { kubectl -n "$NS" scale statefulset/n8n "--replicas=$1" >/dev/null; }

# DonorRegistered events ms-donors has not published yet. The database password stays inside the pod.
pending() {
  # shellcheck disable=SC2016
  kubectl -n "$NS" exec statefulset/postgres -- sh -c 'PGPASSWORD="$POSTGRES_PASSWORD" exec psql -h 127.0.0.1 \
    -U "$POSTGRES_USER" -d "$DONORS_DB_NAME" -tAc "$0"' \
    "SELECT count(*) FROM outbox WHERE published_at IS NULL AND event_type = '$key'"
}

check() {
  local bindings deadline consumers
  bindings=$(broker list_bindings -p "$NS" source_name destination_name routing_key --no-table-headers)
  grep -qxF "$(printf 'yawar.events\t%s\t%s' "$queue" "$key")" <<<"$bindings" ||
    fail "the binding yawar.events -> $queue ($key) is missing"
  # n8n subscribes a moment after it reports ready.
  deadline=$((SECONDS + ${CONSUMER_TIMEOUT_S:-180}))
  while :; do
    consumers=$(broker list_queues -p "$NS" name consumers --no-table-headers | awk -v q="$queue" '$1 == q { print $2 }')
    [ "$consumers" = 1 ] && break
    [ "$SECONDS" -lt "$deadline" ] || fail "$queue has ${consumers:-no} consumer(s) instead of 1 (is the workflow active?)"
    sleep "$poll"
  done
  echo "donor notifications: $queue is bound and has 1 consumer"
  kubectl -n "$NS" exec statefulset/n8n -c n8n -- node /opt/yawar/check.mjs --external-mail
}

pause() {
  local deadline=$((SECONDS + 180))
  scale 0
  while [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; do
    [ "$SECONDS" -lt "$deadline" ] || fail "n8n did not stop"
    sleep "$poll"
  done
  echo "donor notifications: paused (n8n stopped)"
}

resume() {
  local deadline=$((SECONDS + ${DRAIN_TIMEOUT_S:-900})) left
  while :; do
    left=$(pending)
    [ "$left" = 0 ] && break
    [ "$SECONDS" -lt "$deadline" ] ||
      fail "ms-donors still has $left events to publish: n8n stays stopped (run the deploy again once they are sent)"
    sleep "$poll"
  done
  broker purge_queue -p "$NS" "$queue" >/dev/null
  echo "donor notifications: outbox drained, $queue emptied"
  scale 1
  kubectl -n "$NS" rollout status statefulset/n8n --timeout=15m >/dev/null
  check
  echo "donor notifications: resumed"
}

"$ACTION"
