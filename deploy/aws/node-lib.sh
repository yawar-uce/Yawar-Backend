# shellcheck shell=bash
# Shared by the scripts that run on the control-plane node (sourced from the repository checkout).
export KUBECONFIG=${KUBECONFIG:-/etc/kubernetes/admin.conf}
export PATH=$PATH:/snap/bin # the AWS CLI; SSM may not include it
NS=yawar-$ENVIRONMENT

# Where the database tools run (make db-backup / db-restore, ADR-050). DB_MODE:
#   in-cluster (default)  exec into postgres-0, the StatefulSet of the chart
#   rds                   a short-lived Pod inside the cluster (the instance is private) with the Secret rds-master; it
#                         talks to the Service "postgres" (ExternalName of the RDS endpoint) with TLS
# In both modes the commands use $POSTGRES_USER and $POSTGRES_PASSWORD of the target container.
DB_MODE=${DB_MODE:-in-cluster}
DB_TOOLS_POD=yawar-db-tools

# Refreshes the Secret rds-master (username, password), the master login that the Job rds-bootstrap and the tools Pod read.
# RDS rotates the password in Secrets Manager, so a Secret made at the last deployment may be stale: this runs at every
# deployment in RDS mode and at the start of every db backup and restore. The login is read with the credentials of the node
# and written to the Secret through stdin: it is never printed and never in an argument. Where it comes from:
#   RDS_MASTER_SECRET_ARN                      Secrets Manager secret (JSON username and password), or
#   RDS_MASTER_PASSWORD_PARAMETER + RDS_MASTER_USERNAME   SSM SecureString (the fallback mode of the Terraform module);
#   neither given (make db-backup / db-restore): asked to RDS, instance yawar-<env>-postgres (RDS_DB_IDENTIFIER overrides):
#   its master secret, or, if it has none, the SSM parameter /yawar/<env>/rds/master-password.
rds_refresh_master_secret() {
  local arn=${RDS_MASTER_SECRET_ARN:-} parameter=${RDS_MASTER_PASSWORD_PARAMETER:-} user=${RDS_MASTER_USERNAME:-}
  local identifier=${RDS_DB_IDENTIFIER:-yawar-$ENVIRONMENT-postgres} login password verb=create
  if [ -z "$arn" ] && [ -z "$parameter" ]; then
    arn=$(aws rds describe-db-instances --db-instance-identifier "$identifier" \
      --query 'DBInstances[0].MasterUserSecret.SecretArn' --output text)
    if [ -z "$arn" ] || [ "$arn" = None ]; then
      arn=
      parameter=/yawar/$ENVIRONMENT/rds/master-password
      user=$(aws rds describe-db-instances --db-instance-identifier "$identifier" --query 'DBInstances[0].MasterUsername' --output text)
    fi
  fi
  if [ -n "$arn" ]; then
    login=$(aws secretsmanager get-secret-value --secret-id "$arn" --query SecretString --output text)
    user=$(printf '%s' "$login" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["username"], end="")')
    password=$(printf '%s' "$login" | python3 -I -c 'import json,sys; print(json.load(sys.stdin)["password"], end="")')
    unset login
  else
    [ -n "$user" ] || { echo "RDS_MASTER_USERNAME is required with RDS_MASTER_PASSWORD_PARAMETER" >&2; return 1; }
    password=$(aws ssm get-parameter --name "$parameter" --with-decryption --query Parameter.Value --output text)
  fi
  if [ -n "$(kubectl -n "$NS" get secret rds-master --ignore-not-found -o name)" ]; then verb=replace; fi
  {
    printf 'apiVersion: v1\nkind: Secret\nmetadata:\n  name: rds-master\n  labels:\n    app.kubernetes.io/part-of: yawar\ndata:\n'
    printf '  username: "%s"\n' "$(printf '%s' "$user" | base64 | tr -d '\n')"
    printf '  password: "%s"\n' "$(printf '%s' "$password" | base64 | tr -d '\n')"
  } | kubectl -n "$NS" "$verb" -f - >/dev/null
  unset password user
  echo "secret rds-master: ${verb}d"
}

# Image of the tools Pod: postgres:<major>-alpine, the major version that the chart recorded on the Service postgres
# (global.database.engineMajor, the Terraform engine_major_version), so pg_dump is never older than the server.
# DB_TOOLS_IMAGE overrides. Without the annotation the release is not in RDS mode (see the Service type).
db_tools_image() {
  local major
  if [ -n "${DB_TOOLS_IMAGE:-}" ]; then printf '%s' "$DB_TOOLS_IMAGE"; return 0; fi
  major=$(kubectl -n "$NS" get service postgres --ignore-not-found -o 'jsonpath={.metadata.annotations.yawar\.io/engine-major}')
  if [ -z "$major" ]; then
    echo "DB_MODE=rds, but the Service postgres of $NS has no yawar.io/engine-major annotation: the chart is not deployed in RDS mode (set DB_TOOLS_IMAGE to override)" >&2
    return 1
  fi
  printf 'postgres:%s-alpine' "$major"
}

db_tools_start() {
  [ "$DB_MODE" = rds ] || return 0
  local image
  image=$(db_tools_image) || return 1
  rds_refresh_master_secret || return 1 # a rotated master password must not break a backup
  kubectl -n "$NS" delete pod "$DB_TOOLS_POD" --ignore-not-found --wait=true >/dev/null
  # Credentials only by reference to the Secret; nothing secret is in this manifest or in the arguments.
  kubectl -n "$NS" create -f - >/dev/null <<EOF
apiVersion: v1
kind: Pod
metadata:
  name: $DB_TOOLS_POD
  labels: { app.kubernetes.io/name: db-tools, app.kubernetes.io/part-of: yawar }
spec:
  restartPolicy: Never
  automountServiceAccountToken: false
  enableServiceLinks: false
  securityContext: { runAsNonRoot: true, runAsUser: 70, runAsGroup: 70 }
  containers:
    - name: tools
      image: $image
      command: ["sleep", "7200"]
      env:
        - { name: PGHOST, value: "${DB_HOST:-postgres}" }
        - { name: PGPORT, value: "5432" }
        - { name: PGSSLMODE, value: require }
        - name: POSTGRES_USER
          valueFrom: { secretKeyRef: { name: rds-master, key: username } }
        - name: POSTGRES_PASSWORD
          valueFrom: { secretKeyRef: { name: rds-master, key: password } }
      securityContext: { allowPrivilegeEscalation: false, capabilities: { drop: [ALL] }, seccompProfile: { type: RuntimeDefault }, readOnlyRootFilesystem: true }
      resources:
        requests: { cpu: 10m, memory: 64Mi }
        limits: { memory: 256Mi }
EOF
  kubectl -n "$NS" wait --for=condition=Ready "pod/$DB_TOOLS_POD" --timeout=5m >/dev/null
}

db_tools_stop() {
  [ "$DB_MODE" = rds ] || return 0
  kubectl -n "$NS" delete pod "$DB_TOOLS_POD" --ignore-not-found --wait=false >/dev/null 2>&1 || true
}

# <command using $POSTGRES_USER and $POSTGRES_PASSWORD>, stdin passed through
pg_exec() {
  case $DB_MODE in
    rds) kubectl -n "$NS" exec -i "$DB_TOOLS_POD" -- sh -c "export PGPASSWORD=\"\$POSTGRES_PASSWORD\"; $1" ;;
    in-cluster) kubectl -n "$NS" exec -i postgres-0 -c postgres -- sh -c "export PGPASSWORD=\"\$POSTGRES_PASSWORD\"; $1" ;;
    *) echo "DB_MODE must be in-cluster or rds, not '$DB_MODE'" >&2; return 2 ;;
  esac
}

# The cold-chain database (coldchain_db) is on the in-cluster TimescaleDB in every DB_MODE (ADR-049: RDS has no
# TimescaleDB). ts_present: this environment runs it. ts_exec <command using $POSTGRES_USER>: in its pod, stdin passed through.
TS_POD=timescaledb-0
export TS_DB=coldchain_db # for the scripts that source this file
ts_present() { [ -n "$(kubectl -n "$NS" get pod "$TS_POD" --ignore-not-found -o name)" ]; }
ts_exec() { kubectl -n "$NS" exec -i "$TS_POD" -c timescaledb -- sh -c "export PGPASSWORD=\"\$POSTGRES_PASSWORD\"; $1"; }

# --- TLS certificate of the public host (YAW-358). cert-manager keeps it in the Secret the Ingress names. A recreated
# environment that gets it back before the Ingress exists asks Let's Encrypt for nothing (its limits are per week).

# Names of the Secrets the Ingresses of the namespace use for TLS, one per line.
tls_secret_names() {
  kubectl -n "$NS" get ingress -o 'jsonpath={range .items[*].spec.tls[*]}{.secretName}{"\n"}{end}' | sort -u
}

# First host the Ingresses of the namespace serve with TLS, or nothing.
tls_ingress_host() {
  kubectl -n "$NS" get ingress -o 'jsonpath={range .items[*].spec.tls[*]}{range .hosts[*]}{@}{"\n"}{end}{end}' | head -n1
}

# tls_save <secret> <file>: the Secret as it has to be created again: name, type, data, and its labels and annotations
# untouched, because cert-manager compares the issuer annotations with the Certificate and issues again if they differ.
# What only the live object has is left out. Status 1 (and no file): no such Secret, or it holds no certificate yet.
tls_save() {
  kubectl -n "$NS" get secret "$1" --ignore-not-found -o json | python3 -I -c 'import json, sys
raw = sys.stdin.read()
if not raw.strip():
    sys.exit(1)
secret = json.loads(raw)
data = secret.get("data") or {}
if secret.get("type") != "kubernetes.io/tls" or not data.get("tls.crt") or not data.get("tls.key"):
    sys.exit(1)
meta = secret["metadata"]
annotations = {k: v for k, v in (meta.get("annotations") or {}).items() if k != "kubectl.kubernetes.io/last-applied-configuration"}
json.dump({"apiVersion": "v1", "kind": "Secret", "type": secret["type"],
           "metadata": {"name": meta["name"], "labels": meta.get("labels") or {}, "annotations": annotations},
           "data": data}, open(sys.argv[1], "w", encoding="utf-8"))' "$2" || { rm -f "$2"; return 1; }
}

# tls_usable <host>, certificate (PEM) on stdin: it is for that host and has more than TLS_MIN_DAYS (15) days left.
# Otherwise status 1 and the reason on stdout.
tls_usable() {
  local pem days=${TLS_MIN_DAYS:-15}
  pem=$(cat)
  if [ -z "$pem" ] || ! openssl x509 -noout <<<"$pem" >/dev/null 2>&1; then echo "it holds no certificate"; return 1; fi
  if ! openssl x509 -noout -checkhost "$1" <<<"$pem" 2>/dev/null | grep -q "does match certificate"; then
    echo "it is not for the host $1"
    return 1
  fi
  if ! openssl x509 -noout -checkend $((days * 86400)) <<<"$pem" >/dev/null 2>&1; then
    echo "it has $days days or less left (it expires on $(openssl x509 -noout -enddate <<<"$pem" | cut -d= -f2))"
    return 1
  fi
}

# tls_restore <file of tls_save> <host>: puts the Secret back unless the cluster already holds a usable certificate.
# One that is not usable (another host, about to expire) is skipped with the reason: cert-manager then requests a new
# one, as it would have done anyway. The namespace is created if it is missing: this runs before the chart is installed.
# Prints what it did; the key is never printed.
tls_restore() {
  local file=$1 host=$2 name pem reason current verb=create
  name=$(python3 -I -c 'import json, sys; print(json.load(open(sys.argv[1], encoding="utf-8"))["metadata"]["name"])' "$file") || return 1
  [[ $name =~ ^[a-z0-9]([a-z0-9.-]*[a-z0-9])?$ ]] || { echo "tls: unexpected Secret name in the backup" >&2; return 1; }
  pem=$(python3 -I -c 'import base64, json, sys
sys.stdout.write(base64.b64decode(json.load(open(sys.argv[1], encoding="utf-8"))["data"]["tls.crt"]).decode())' "$file") || return 1
  if ! reason=$(tls_usable "$host" <<<"$pem"); then
    echo "tls: the certificate of the backup ($name) is not restored: $reason; cert-manager will request a new one"
    return 0
  fi
  kubectl get namespace "$NS" >/dev/null 2>&1 || kubectl create namespace "$NS" >/dev/null
  current=$(kubectl -n "$NS" get secret "$name" --ignore-not-found -o 'jsonpath={.data.tls\.crt}' | base64 -d 2>/dev/null || true)
  if [ -n "$current" ]; then
    if tls_usable "$host" <<<"$current" >/dev/null; then
      echo "tls: the certificate of this cluster ($name, for $host) is kept: it is still good"
      return 0
    fi
    verb=replace
  fi
  kubectl -n "$NS" "$verb" -f "$file" >/dev/null
  echo "tls: certificate of $host restored into the Secret $name (it expires on $(openssl x509 -noout -enddate <<<"$pem" | cut -d= -f2))"
}

# Workload that writes to the database of a service: n8n is a StatefulSet, the others are Deployments.
workload_kind() { if [ "$1" = n8n ]; then echo statefulset; else echo deployment; fi; }

# Value of <key> of the Kubernetes Secret <name>; never printed by the callers.
secret() { kubectl -n "$NS" get secret "$1" -o "go-template={{index .data \"$2\" | base64decode}}"; }

# RDS mode is sticky (ADR-050). A release that already runs on RDS (Service "postgres" of type ExternalName) must not be
# deployed in a form that renders the in-cluster PostgreSQL again: it would start on an empty volume and the services would
# silently leave the data in RDS. Also, an RDS endpoint without a master login would fail late, inside a Helm hook.
# Env: RDS_ADDRESS, RDS_MASTER_SECRET_ARN, RDS_MASTER_PASSWORD_PARAMETER, RDS_MASTER_USERNAME,
#      RDS_ALLOW_LEAVE_RDS=yes (explicit override: go back to the in-cluster PostgreSQL on purpose, after a make db-backup)
rds_deploy_guard() {
  local type host
  type=$(kubectl -n "$NS" get service postgres --ignore-not-found -o 'jsonpath={.spec.type}')
  if [ "$type" = ExternalName ] && [ -z "${RDS_ADDRESS:-}" ] && [ "${RDS_ALLOW_LEAVE_RDS:-}" != yes ]; then
    host=$(kubectl -n "$NS" get service postgres -o 'jsonpath={.spec.externalName}')
    {
      echo "Refusing to deploy: $NS already runs on RDS (Service postgres is an ExternalName to $host),"
      echo "but RDS_ADDRESS is empty, so this deployment would render the in-cluster PostgreSQL on an empty volume."
      echo "Turn rds_enabled on again in Terraform (output rds_address), or, to leave RDS on purpose after a"
      echo "make db-backup, set RDS_ALLOW_LEAVE_RDS=yes."
    } >&2
    return 1
  fi
  if [ -n "${RDS_ADDRESS:-}" ]; then
    if [ -z "${RDS_MASTER_SECRET_ARN:-}" ] && [ -z "${RDS_MASTER_PASSWORD_PARAMETER:-}" ]; then
      echo "RDS_ADDRESS is set but neither RDS_MASTER_SECRET_ARN nor RDS_MASTER_PASSWORD_PARAMETER is: the job that creates the databases could not log in. Nothing was changed." >&2
      return 1
    fi
    if [ -z "${RDS_MASTER_SECRET_ARN:-}" ] && [ -z "${RDS_MASTER_USERNAME:-}" ]; then
      echo "RDS_MASTER_PASSWORD_PARAMETER needs RDS_MASTER_USERNAME. Nothing was changed." >&2
      return 1
    fi
  fi
}

# Dedicated nodes (one per microservice). NODE_ROLES is "<private ip>=<service>,...". The join token in the bootstrap of the
# control plane expires after 24 h, so it is made valid again for the workers that are still trying to join; then each node
# gets the label and the taint yawar.io/service=<service>, which only the pods of that service select and tolerate.
prepare_service_nodes() {
  local roles=${NODE_ROLES:-} config=${KUBEADM_CONFIG:-/etc/kubernetes/kubeadm.yaml} pair ip service node token missing
  [ -n "$roles" ] || return 0
  local -a pairs
  IFS=, read -ra pairs <<<"$roles"
  missing=no
  for pair in "${pairs[@]}"; do [ -n "$(node_by_ip "${pair%%=*}")" ] || missing=yes; done
  if [ "$missing" = yes ]; then
    token=$(sed -n 's/^ *- token: "\(.*\)"$/\1/p' "$config")
    [ -n "$token" ] || { echo "no join token in $config" >&2; return 1; }
    kubeadm token list -o jsonpath='{.token}{"\n"}' 2>/dev/null | grep -qxF "$token" || kubeadm token create "$token" --ttl 2h >/dev/null
  fi
  for pair in "${pairs[@]}"; do
    ip=${pair%%=*} service=${pair#*=} node=
    for _ in $(seq 1 "${NODE_JOIN_ATTEMPTS:-180}"); do
      node=$(node_by_ip "$ip")
      [ -n "$node" ] && break
      sleep "${NODE_JOIN_WAIT_S:-10}"
    done
    [ -n "$node" ] || { echo "the node of $service ($ip) did not join: see /var/log/yawar-bootstrap.log on it" >&2; return 1; }
    kubectl label node "$node" "yawar.io/service=$service" --overwrite >/dev/null
    kubectl taint node "$node" "yawar.io/service=$service:NoSchedule" --overwrite >/dev/null
    echo "node $node: $service"
  done
}

node_by_ip() {
  kubectl get nodes -o jsonpath='{range .items[*]}{.status.addresses[?(@.type=="InternalIP")].address}{" "}{.metadata.name}{"\n"}{end}' |
    awk -v ip="$1" '$1 == ip {print $2}'
}
