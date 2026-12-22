#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root), before the chart is installed (YAW-364): gets the sources of the commit,
# so that the scripts that run before node-deploy.sh find them, and says whether the cluster has its data.
#
# The cluster remembers where its data comes from in the ConfigMap yawar-data (key origin):
#   pending         a new cluster: the data is still to come (the restore of the deployment, or the seed data)
#   backup:<object> restored from that backup (node-db-restore.sh writes it when it finishes)
#   seed            runs on the seed data on purpose (data=seed, or the first deployment of the environment)
#   existing        was running, with its data, before this was introduced
#
#   ACTION=prepare  prints "data-state: new" (origin pending) or "data-state: in-use (origin ...)". A cluster without the
#                   ConfigMap is new, unless the release of the chart is already deployed: then it is "existing".
#   ACTION=mark     ORIGIN=seed: the seed data is accepted as the data of this cluster.
#
# Env: ENVIRONMENT (qa|production), GIT_SHA, ACTION, ORIGIN, REPO_URL, SRC_DIR, BOOTSTRAP_MARKER
set -euo pipefail
export HOME=${HOME:-/root}
export PATH=$PATH:/snap/bin

: "${ENVIRONMENT:?}" "${GIT_SHA:?}" "${ACTION:?}"
case $ACTION in
  prepare) ;;
  mark) [ "${ORIGIN:-}" = seed ] || { echo "ORIGIN must be seed, not '${ORIGIN:-}'" >&2; exit 2; } ;;
  *) echo "usage: ENVIRONMENT=qa|production GIT_SHA=<commit> ACTION=prepare|mark [ORIGIN=seed]" >&2; exit 2 ;;
esac
REPO_URL=${REPO_URL:-https://github.com/yawar-uce/Yawar-Backend.git}
SRC_DIR=${SRC_DIR:-/opt/yawar/src}
marker=${BOOTSTRAP_MARKER:-/var/lib/yawar/bootstrap.done}

for _ in $(seq 1 150); do [ -f "$marker" ] && break; sleep 10; done
[ -f "$marker" ] || { echo "the node bootstrap did not finish: see /var/log/yawar-bootstrap.log" >&2; exit 1; }
[ -d "$SRC_DIR/.git" ] || git clone -q "$REPO_URL" "$SRC_DIR"
git -C "$SRC_DIR" fetch -q origin
git -C "$SRC_DIR" checkout -q --force "$GIT_SHA"
# shellcheck source=deploy/aws/node-lib.sh
. "$SRC_DIR/deploy/aws/node-lib.sh"

for _ in $(seq 1 60); do kubectl get --raw=/readyz >/dev/null 2>&1 && break; sleep 10; done
kubectl create namespace "$NS" --dry-run=client -o yaml | kubectl apply -f - >/dev/null
kubectl label namespace "$NS" pod-security.kubernetes.io/enforce=baseline app.kubernetes.io/part-of=yawar --overwrite >/dev/null

if [ "$ACTION" = mark ]; then
  data_origin_set "$ORIGIN"
  echo "data-state: in-use (origin $ORIGIN)"
  exit 0
fi

origin=$(data_origin)
if [ -z "$origin" ]; then
  origin=pending
  release=$(helm status yawar -n "$NS" -o json 2>/dev/null |
    python3 -I -c 'import json, sys; print(json.load(sys.stdin)["info"]["status"])' 2>/dev/null || true)
  if [ "$release" = deployed ]; then origin=existing; fi
  data_origin_set "$origin"
fi
if [ "$origin" = pending ]; then
  echo "data-state: new (this cluster has not received its data yet)"
else
  echo "data-state: in-use (origin $origin: a deployment does not replace the data of this cluster)"
fi
