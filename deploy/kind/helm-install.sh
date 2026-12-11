#!/usr/bin/env bash
# Installs the chart deploy/helm/yawar (qa values) on the local kind cluster as a smoke test (YAW-219):
# local images, ingress-nginx, Secrets generated once, configuration from the local yawar-config clone.
# Needs `make kind-up`, the images yawar/<service>:local and yawar/samba-ad (make up PROFILE=platform / ad) and
# yawar/web:local (docker build -f web/Dockerfile -t yawar/web:local . in Yawar-Frontend).
# Env: YAWAR_CONFIG_DIR (default ../yawar-config), HELM_TIMEOUT (default 15m).
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
cluster=${KIND_CLUSTER:-yawar}
context=kind-$cluster
ns=yawar-qa
config_dir=${YAWAR_CONFIG_DIR:-$root/../yawar-config}
ingress=https://raw.githubusercontent.com/kubernetes/ingress-nginx/controller-v1.12.1/deploy/static/provider/kind/deploy.yaml
k() { kubectl --context "$context" "$@"; }

images=(yawar/config-server:local yawar/discovery-service:local yawar/api-gateway:local yawar/ms-donors:local
  yawar/samba-ad:4.17-debian12.13 yawar/web:local)
for image in "${images[@]}"; do
  docker image inspect "$image" >/dev/null 2>&1 || { echo "image $image is missing: build it first" >&2; exit 1; }
done
[ -f "$config_dir/application.yml" ] || { echo "no yawar-config clone at $config_dir" >&2; exit 1; }
kind load docker-image --name "$cluster" "${images[@]}"

if ! k get ingressclass nginx >/dev/null 2>&1; then
  k apply -f "$ingress"
fi
k -n ingress-nginx rollout status deployment/ingress-nginx-controller --timeout=300s

k apply -f "$root/deploy/kind/namespaces.yaml" >/dev/null
KUBE_CONTEXT=$context "$root/deploy/helm/yawar/create-secrets.sh" qa "$ns"
k -n "$ns" create configmap yawar-config-local --from-file="$config_dir" --dry-run=client -o yaml | k apply -f -

helm dependency update "$root/deploy/helm/yawar" >/dev/null
helm upgrade --install yawar "$root/deploy/helm/yawar" --kube-context "$context" -n "$ns" \
  -f "$root/deploy/helm/yawar/values-qa.yaml" -f "$root/deploy/helm/yawar/values-kind.yaml" \
  --wait --timeout "${HELM_TIMEOUT:-15m}"
k -n "$ns" get pods
