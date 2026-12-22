#!/usr/bin/env bash
# The TLS certificate of a backup, restored into a recreated environment, is accepted by cert-manager: no new
# certificate is requested (YAW-358). A real cert-manager (the version of the nodes) runs in a throwaway kind cluster, with
# a CA issuer named like the real one (letsencrypt-prod) and the Ingress of the chart; nothing leaves the PC.
#
#   1. the Ingress gets its certificate (one CertificateRequest);
#   2. it is saved with tls_save of deploy/aws/node-lib.sh, as node-db-backup.sh does;
#   3. the namespace is deleted and created again (the environment was destroyed), the Secret is put back with
#      tls_restore, as node-db-restore.sh does before the chart is installed, and the Ingress is created again:
#      cert-manager must make the Certificate ready with the restored Secret and request nothing;
#   4. control: the same without restoring requests a new certificate, so the check of step 3 can fail.
#
# Usage: make kind-tls-test      Env: KEEP_CLUSTER=1 keeps the cluster for inspection. Needs Docker, kind, kubectl, helm.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
cluster=yawar-tls-test
host=qa.yawar.example
work=$(mktemp -d)
export KUBECONFIG=$work/kubeconfig
failures=0
cleanup() {
  if [ -z "${KEEP_CLUSTER:-}" ]; then kind delete cluster --name "$cluster" >/dev/null 2>&1 || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
eq() { [ "$1" = "$2" ]; }
differ() { [ "$1" != "$2" ]; }

kind delete cluster --name "$cluster" >/dev/null 2>&1 || true
kind create cluster --name "$cluster" --kubeconfig "$KUBECONFIG" --wait 180s >/dev/null 2>&1
version=$(sed -n 's/^ *cert_manager *= *"\(v[0-9.]*\)".*/\1/p' "$root/infra/terraform/modules/yawar-k8s/main.tf")
[ -n "$version" ] || { echo "the cert-manager version of the nodes was not found" >&2; exit 1; }
"$root/.github/scripts/retry.sh" 3 20 helm upgrade --install cert-manager cert-manager --repo https://charts.jetstack.io \
  --version "$version" --namespace cert-manager --create-namespace --set crds.enabled=true --wait --timeout 10m >/dev/null
echo "cert-manager $version runs in the kind cluster $cluster"

# An issuer with the name of the real one, so the Secret carries the same annotations; a private CA instead of Let's Encrypt.
for _ in $(seq 1 30); do
  if kubectl apply -f - >/dev/null 2>&1 <<'ISSUER'; then break; fi
apiVersion: cert-manager.io/v1
kind: ClusterIssuer
metadata: { name: bootstrap }
spec: { selfSigned: {} }
---
apiVersion: cert-manager.io/v1
kind: Certificate
metadata: { name: test-ca, namespace: cert-manager }
spec:
  isCA: true
  commonName: yawar-test-ca
  secretName: test-ca
  issuerRef: { name: bootstrap, kind: ClusterIssuer }
---
apiVersion: cert-manager.io/v1
kind: ClusterIssuer
metadata: { name: letsencrypt-prod }
spec: { ca: { secretName: test-ca } }
ISSUER
  sleep 5
done
kubectl wait --for=condition=Ready clusterissuer/letsencrypt-prod --timeout=120s >/dev/null

# The Ingress of the chart, as qa renders it.
ingress=$work/ingress.yaml
helm dependency update "$root/deploy/helm/yawar" >/dev/null 2>&1 || true
helm template yawar "$root/deploy/helm/yawar" -f "$root/deploy/helm/yawar/values-qa.yaml" \
  --set "global.publicUrl=https://$host" --set-string global.image.tag=test --set-string web.image.tag=test \
  --show-only templates/ingress.yaml 2>/dev/null >"$ingress"
grep -q "cert-manager.io/cluster-issuer: letsencrypt-prod" "$ingress" || { echo "the Ingress of the chart names no issuer" >&2; exit 1; }
secret=$(sed -n 's/^ *secretName: *//p' "$ingress" | head -1)

export ENVIRONMENT=qa SRC_DIR=$root
# shellcheck source=deploy/aws/node-lib.sh
. "$root/deploy/aws/node-lib.sh"

environment() { # creates the namespace and the Ingress, and waits for the certificate
  kubectl create namespace "$NS" >/dev/null
  kubectl -n "$NS" apply -f "$ingress" >/dev/null
  for _ in $(seq 1 60); do
    kubectl -n "$NS" get certificate "$secret" >/dev/null 2>&1 && break
    sleep 2
  done
  kubectl -n "$NS" wait --for=condition=Ready "certificate/$secret" --timeout=180s >/dev/null
}
destroy() { kubectl delete namespace "$NS" --wait=true --timeout=180s >/dev/null; }
serial() { kubectl -n "$NS" get secret "$secret" -o 'jsonpath={.data.tls\.crt}' | base64 -d | openssl x509 -noout -serial; }
requests() { kubectl -n "$NS" get certificaterequests.cert-manager.io -o name | wc -l | tr -d ' '; }

environment
first=$(serial)
check "the Ingress of the chart gets its certificate from cert-manager" eq "$(requests)" 1
check "the backup saves the Secret of the certificate" tls_save "$secret" "$work/saved.json"
check "... with the issuer annotations cert-manager compares" grep -q '"cert-manager.io/issuer-name": *"letsencrypt-prod"' "$work/saved.json"

destroy # tls_restore creates the namespace itself: it runs before the chart is installed
check "the restore puts the Secret back before the chart is installed" tls_restore "$work/saved.json" "$host"
kubectl -n "$NS" apply -f "$ingress" >/dev/null
for _ in $(seq 1 60); do
  kubectl -n "$NS" get certificate "$secret" >/dev/null 2>&1 && break
  sleep 2
done
check "cert-manager makes the Certificate ready with the restored Secret" \
  kubectl -n "$NS" wait --for=condition=Ready "certificate/$secret" --timeout=180s
sleep 20 # time for an issuance to start, if cert-manager wanted one
check "... and requests no new certificate" eq "$(requests)" 0
check "... the certificate served is the one of the backup" eq "$(serial)" "$first"
check "... and no issuance is in progress" eq "$(kubectl -n "$NS" get certificate "$secret" -o 'jsonpath={.status.conditions[?(@.type=="Issuing")].status}')" ""

# Control: without the restore a recreated environment asks for a new certificate.
destroy
environment
check "control: without the restore a new certificate is requested" eq "$(requests)" 1
check "... and it is another certificate" differ "$(serial)" "$first"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "all checks passed"
