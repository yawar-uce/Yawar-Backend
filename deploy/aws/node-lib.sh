# shellcheck shell=bash
# Shared by the scripts that run on the control-plane node (sourced from the repository checkout).
export KUBECONFIG=${KUBECONFIG:-/etc/kubernetes/admin.conf}
export PATH=$PATH:/snap/bin # the AWS CLI; SSM may not include it
NS=yawar-$ENVIRONMENT

# Value of <key> of the Kubernetes Secret <name>; never printed by the callers.
secret() { kubectl -n "$NS" get secret "$1" -o "go-template={{index .data \"$2\" | base64decode}}"; }
