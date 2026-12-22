#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root): waits for the cluster, checks out the public repository at the commit,
# creates the missing Secrets and installs the chart.
#
# Env: ENVIRONMENT (qa|production), GIT_SHA, PUBLIC_URL, REGISTRY, IMAGE_TAG, WEB_TAG, AWS_REGION,
#      IMAGE_TAGS        optional "service=tag,..." (YAW-224): each service keeps its own image, unchanged ones are
#                        not restarted; IMAGE_TAG stays the default of the others
#      RDS_ADDRESS       (RDS, ADR-050) endpoint of the instance: installs with values-rds.yaml (no in-cluster PostgreSQL);
#                        RDS_MASTER_SECRET_ARN or RDS_MASTER_PASSWORD_PARAMETER + RDS_MASTER_USERNAME give the master login
#                        to rds_refresh_master_secret (node-lib.sh; required with RDS_ADDRESS: the deployment stops without one of them).
#                        Empty: PostgreSQL stays in the cluster, but a release that already runs on RDS refuses the
#                        deployment (rds_deploy_guard in node-lib.sh) unless RDS_ALLOW_LEAVE_RDS=yes.
#      NODE_ROLES        optional "ip=service,...": the dedicated nodes (node-lib.sh)
#      RDS_ENGINE_MAJOR  PostgreSQL major version of the instance (Terraform output): the image tag of the Job and of the tools
#      INPUT_PARAMETER   SSM SecureString with a JSON object: CONFIG_GIT_TOKEN, SMTP_USER, SMTP_PASSWORD, ...
#      REPO_URL, SRC_DIR, BOOTSTRAP_MARKER, HELM_EXTRA_ARGS: overrides for tests
set -euo pipefail
export HOME=${HOME:-/root}
export PATH=$PATH:/snap/bin # the AWS CLI; SSM may not include it

: "${ENVIRONMENT:?}" "${GIT_SHA:?}" "${PUBLIC_URL:?}" "${IMAGE_TAG:?}" "${WEB_TAG:?}" "${INPUT_PARAMETER:?}"
REPO_URL=${REPO_URL:-https://github.com/yawar-uce/Yawar-Backend.git}
SRC_DIR=${SRC_DIR:-/opt/yawar/src}
marker=${BOOTSTRAP_MARKER:-/var/lib/yawar/bootstrap.done}

for _ in $(seq 1 150); do [ -f "$marker" ] && break; sleep 10; done
[ -f "$marker" ] || { echo "the node bootstrap did not finish: see /var/log/yawar-bootstrap.log" >&2; tail -20 /var/log/yawar-bootstrap.log >&2 || true; exit 1; }
command -v aws >/dev/null || snap install aws-cli --classic >/dev/null

[ -d "$SRC_DIR/.git" ] || git clone -q "$REPO_URL" "$SRC_DIR"
git -C "$SRC_DIR" fetch -q origin
git -C "$SRC_DIR" checkout -q --force "$GIT_SHA"
# shellcheck source=deploy/aws/node-lib.sh
. "$SRC_DIR/deploy/aws/node-lib.sh"

# After a start of a stopped instance the API server needs a moment.
for _ in $(seq 1 60); do kubectl get --raw=/readyz >/dev/null 2>&1 && break; sleep 10; done
prepare_service_nodes || exit 1
kubectl wait --for=condition=Ready nodes --all --timeout=10m >/dev/null
kubectl create namespace "$NS" --dry-run=client -o yaml | kubectl apply -f - >/dev/null
kubectl label namespace "$NS" pod-security.kubernetes.io/enforce=baseline app.kubernetes.io/part-of=yawar --overwrite >/dev/null
rds_deploy_guard || exit 1 # before any Secret or release is touched

# Secrets given by CI: read into variables only.
input=$(aws ssm get-parameter --name "$INPUT_PARAMETER" --with-decryption --query Parameter.Value --output text)
for name in CONFIG_GIT_TOKEN SMTP_USER SMTP_PASSWORD SMTP_FROM N8N_ADMIN_EMAIL N8N_OWNER_EMAIL \
  N8N_OWNER_PASSWORD DONORS_BLOOD_TYPE_KEY DONORS_KEYCLOAK_CLIENT_SECRET; do
  value=$(printf '%s' "$input" | python3 -I -c 'import json,sys; print(json.load(sys.stdin).get(sys.argv[1], ""), end="")' "$name")
  export "$name=$value"
done
# SECRETS_STORE=ssm (YAW-355): the stable secrets come back from SSM when the environment was destroyed and recreated.
SECRETS_STORE=ssm "$SRC_DIR/deploy/helm/yawar/create-secrets.sh" "$ENVIRONMENT" "$NS"
if [ -n "${RDS_ADDRESS:-}" ]; then rds_refresh_master_secret; fi # the master login for the Job rds-bootstrap
unset input CONFIG_GIT_TOKEN SMTP_USER SMTP_PASSWORD SMTP_FROM N8N_ADMIN_EMAIL N8N_OWNER_EMAIL N8N_OWNER_PASSWORD DONORS_BLOOD_TYPE_KEY DONORS_KEYCLOAK_CLIENT_SECRET

values=$([ "$ENVIRONMENT" = production ] && echo prod || echo qa)
chart=$SRC_DIR/deploy/helm/yawar
helm dependency update "$chart" >/dev/null 2>&1
read -ra extra <<<"${HELM_EXTRA_ARGS:-}"
if [ -n "${RDS_ADDRESS:-}" ]; then
  extra+=(-f "$chart/values-rds.yaml" --set-string "global.database.host=$RDS_ADDRESS")
  if [ -n "${RDS_ENGINE_MAJOR:-}" ]; then extra+=(--set-string "global.database.engineMajor=$RDS_ENGINE_MAJOR"); fi
fi
tag_args=()
IFS=, read -ra pairs <<<"${IMAGE_TAGS:-}"
for pair in "${pairs[@]}"; do
  service=${pair%%=*} tag=${pair#*=}
  key=$service
  if [ "$service" = samba-ad ]; then key=sambaAd; fi
  if [ "$service" = coldchain-simulator ]; then key=coldchainSimulator; fi
  tag_args+=(--set-string "$key.image.tag=$tag")
done
if ! helm upgrade --install yawar "$chart" -n "$NS" -f "$chart/values-$values.yaml" \
  --set "global.publicUrl=$PUBLIC_URL" --set "global.image.registry=${REGISTRY:-}" \
  --set-string "global.image.tag=$IMAGE_TAG" --set-string "web.image.tag=$WEB_TAG" "${tag_args[@]}" \
  --set-string "n8n.deployId=$(date -u +%Y%m%dT%H%M%SZ)" "${extra[@]}" \
  --wait --timeout 20m >/tmp/yawar-helm.log 2>&1; then
  grep -v 'walk.go' /tmp/yawar-helm.log | tail -20 >&2
  kubectl -n "$NS" get pods >&2
  exit 1
fi
kubectl -n "$NS" get pods
