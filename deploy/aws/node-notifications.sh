#!/usr/bin/env bash
# Runs on the control-plane node: stops or restarts the donor notifications of n8n while the tests of CI register test
# donors, by removing and restoring the binding of its queue (deploy/n8n/setup.mjs). Events published while paused are
# not queued, so no email is sent for them. A new n8n pod restores the binding too.
#
# Env: ENVIRONMENT (qa only), ACTION (pause|resume), SRC_DIR, SETTLE_S (30: wait for the outbox before resuming)
set -euo pipefail
: "${ENVIRONMENT:?}" "${ACTION:?}"
[ "$ENVIRONMENT" = qa ] || { echo "notifications are only paused in qa" >&2; exit 2; }
case $ACTION in
  pause) operation=(delete binding --idempotently) ;;
  resume) operation=(declare binding) ;;
  *) echo "ACTION must be pause or resume" >&2; exit 2 ;;
esac
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"

if [ "$ACTION" = resume ]; then sleep "${SETTLE_S:-30}"; fi
# The broker credentials stay inside the pod, which has them in its environment.
# shellcheck disable=SC2016
kubectl -n "$NS" exec statefulset/rabbitmq -- sh -c \
  'RABBITMQADMIN_USERNAME=$RABBITMQ_DEFAULT_USER RABBITMQADMIN_PASSWORD=$RABBITMQ_DEFAULT_PASS exec rabbitmqadmin --non-interactive --vhost "$0" "$@"' \
  "$NS" "${operation[@]}" --source yawar.events --destination-type queue --destination n8n.donor-registered \
  --routing-key donors.donor.registered
echo "donor notifications: ${ACTION}d"
