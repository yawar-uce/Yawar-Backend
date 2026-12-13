#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root) right after Terraform: lets the dedicated nodes join the cluster and labels
# them (prepare_service_nodes in node-lib.sh). A new node only tries to join for 30 minutes and the join token of an old
# cluster has expired, so this cannot wait for the Helm deployment, which the part that only applies Terraform never runs.
#
# Env: ENVIRONMENT (qa|production), GIT_SHA, NODE_ROLES ("ip=service,..."), REPO_URL, SRC_DIR, BOOTSTRAP_MARKER
set -euo pipefail
export HOME=${HOME:-/root}
export PATH=$PATH:/snap/bin

: "${ENVIRONMENT:?}" "${GIT_SHA:?}" "${NODE_ROLES:?}"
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
prepare_service_nodes
kubectl get nodes -L yawar.io/service
