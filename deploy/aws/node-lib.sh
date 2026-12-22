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

# --- The directory (Samba AD, YAW-359). Its state is the data volume of the StatefulSet samba-ad: the database with
# every account (object id, password, groups), sysvol and smb.conf. It is copied and put back as a whole, with Samba AD
# stopped (a consistent database), through a short-lived Pod of the same image on the same volume claim. The LDAPS
# certificate is not in it: it is the Secret samba-ad-tls of the cluster, mounted over tls/, which Keycloak trusts too.
AD_STS=samba-ad
AD_POD=samba-ad-0
AD_TOOLS_POD=yawar-ad-tools
AD_DATA=/var/lib/samba
ad_stopped=no
ad_tools_up=no

ad_present() { [ -n "$(kubectl -n "$NS" get statefulset "$AD_STS" --ignore-not-found -o name)" ]; }

ad_stop() {
  ad_stopped=yes
  kubectl -n "$NS" scale statefulset "$AD_STS" --replicas=0 >/dev/null || return 1
  kubectl -n "$NS" wait --for=delete "pod/$AD_POD" --timeout=5m >/dev/null
}

# Ready means that LDAPS answers and the seed of the chart has run (it creates nothing that the directory already has).
ad_start() {
  kubectl -n "$NS" scale statefulset "$AD_STS" --replicas=1 >/dev/null || return 1
  kubectl -n "$NS" rollout status "statefulset/$AD_STS" --timeout=15m >/dev/null || return 1
  ad_stopped=no
}

# After a copy that failed: the volume was only read, so Samba AD starts again.
ad_resume() {
  [ "$ad_stopped" = yes ] || return 0
  ad_tools_stop
  ad_start || echo "WARNING: Samba AD could not be started again: kubectl -n $NS scale statefulset $AD_STS --replicas=1" >&2
}

# The tools Pod: the image of Samba AD (its tar and ldbsearch) on the volume claim, scheduled like the StatefulSet (node
# selector, tolerations, pull secrets). It gets no Secret.
ad_tools_start() {
  local manifest
  manifest=$(mktemp) || return 1
  kubectl -n "$NS" get statefulset "$AD_STS" -o json | python3 -I -c 'import json, sys
spec = json.load(sys.stdin)["spec"]["template"]["spec"]
pod = {"apiVersion": "v1", "kind": "Pod",
       "metadata": {"name": sys.argv[1], "labels": {"app.kubernetes.io/name": "ad-tools", "app.kubernetes.io/part-of": "yawar"}},
       "spec": {"restartPolicy": "Never", "automountServiceAccountToken": False, "enableServiceLinks": False,
                "containers": [{"name": "tools", "image": spec["containers"][0]["image"], "command": ["sleep", "7200"],
                                "volumeMounts": [{"name": "data", "mountPath": sys.argv[2]}],
                                "resources": {"requests": {"cpu": "10m", "memory": "64Mi"}, "limits": {"memory": "512Mi"}}}],
                "volumes": [{"name": "data", "persistentVolumeClaim": {"claimName": sys.argv[3]}}]}}
for key in ("imagePullSecrets", "nodeSelector", "tolerations", "affinity"):
    if spec.get(key):
        pod["spec"][key] = spec[key]
json.dump(pod, sys.stdout)' "$AD_TOOLS_POD" "$AD_DATA" "data-$AD_POD" >"$manifest" || { rm -f "$manifest"; return 1; }
  kubectl -n "$NS" delete pod "$AD_TOOLS_POD" --ignore-not-found --wait=true >/dev/null 2>&1 || true # left by a run that died
  ad_tools_up=yes
  kubectl -n "$NS" create -f "$manifest" >/dev/null || { rm -f "$manifest"; return 1; }
  rm -f "$manifest"
  if ! kubectl -n "$NS" wait --for=condition=Ready "pod/$AD_TOOLS_POD" --timeout="${AD_TOOLS_TIMEOUT:-5m}" >/dev/null 2>&1; then
    # It must run on the node that holds the volume of Samba AD; the cluster says why it does not.
    echo "directory: the helper Pod $AD_TOOLS_POD was not running after ${AD_TOOLS_TIMEOUT:-5m}:" \
      "$(kubectl -n "$NS" get pod "$AD_TOOLS_POD" --ignore-not-found \
        -o 'jsonpath={.status.conditions[?(@.type=="PodScheduled")].message} {.status.containerStatuses[0].state.waiting.reason}' 2>/dev/null | cut -c1-300)" >&2
    return 1
  fi
}

ad_tools_stop() {
  [ "$ad_tools_up" = yes ] || return 0
  kubectl -n "$NS" delete pod "$AD_TOOLS_POD" --ignore-not-found --wait=true >/dev/null 2>&1 || true
  ad_tools_up=no
}

ad_tools_exec() { kubectl -n "$NS" exec -i "$AD_TOOLS_POD" -c tools -- bash -c "$1"; } # <command>, stdin passed through

# "<number of accounts> <SHA-256 of their names and object ids>", read from the stopped database in the tools Pod. The
# backup records it and the restore compares it: the directory that came back has the same people with the same ids.
ad_accounts_digest() {
  local list
  list=$(ad_tools_exec "ln -sf $AD_DATA/smb.conf /etc/samba/smb.conf && ldbsearch -H $AD_DATA/private/sam.ldb '(&(objectCategory=person)(objectClass=user))' sAMAccountName objectGUID" </dev/null |
    awk '/^sAMAccountName: / { name = $2 } /^objectGUID: / { id = $2 }
      /^$/ { if (name != "" && id != "") print name, id; name = ""; id = "" }
      END { if (name != "" && id != "") print name, id }' | LC_ALL=C sort) || return 1
  [ -n "$list" ] || return 1
  printf '%s %s\n' "$(wc -l <<<"$list" | tr -d ' ')" "$(sha256sum <<<"$list" | cut -d' ' -f1)"
}

# ad_backup <new folder>: samba.tar (the data volume, without the mount point of the LDAPS certificate) and accounts (the
# digest above). Samba AD is stopped meanwhile, about a minute in which staff cannot sign in. Prints the number of accounts.
ad_backup() {
  local digest
  mkdir -m 700 "$1" || return 1
  ad_stop || return 1
  ad_tools_start || return 1
  ad_tools_exec "tar -C $AD_DATA --exclude=./tls --warning=no-file-ignored --numeric-owner --xattrs --xattrs-include='*' -cpf - ." </dev/null >"$1/samba.tar" || return 1
  tar -tf "$1/samba.tar" ./private/sam.ldb >/dev/null 2>&1 || { echo "directory: the copy holds no database" >&2; return 1; }
  digest=$(ad_accounts_digest) || { echo "directory: the accounts of the copy could not be read" >&2; return 1; }
  printf '%s\n' "$digest" >"$1/accounts"
  ad_tools_stop
  ad_start || return 1
  echo "directory: ${digest%% *} accounts saved (Samba AD was stopped for the copy and runs again)"
}

# ad_replace <folder of ad_backup>: REPLACES the data volume with the copy and checks that the accounts are the ones the
# backup lists. On a failure Samba AD stays stopped (the caller keeps Keycloak stopped too); running it again is safe.
ad_replace() {
  local digest
  ad_stop || return 1
  ad_tools_start || return 1
  ad_tools_exec "find $AD_DATA -mindepth 1 ! -path $AD_DATA/tls ! -path '$AD_DATA/tls/*' -delete && tar -C $AD_DATA --numeric-owner --xattrs --xattrs-include='*' -xpf -" \
    <"$1/samba.tar" || { echo "directory: the copy of the backup could not be put back" >&2; return 1; }
  digest=$(ad_accounts_digest) || { echo "directory: the accounts of the restored directory could not be read" >&2; return 1; }
  if [ "$digest" != "$(cat "$1/accounts")" ]; then
    echo "directory: the accounts of the restored directory are not the ones of the backup" >&2
    return 1
  fi
  ad_tools_stop
  ad_start || return 1
  echo "directory restored: ${digest%% *} accounts (ids match)"
}

# The object ids of the accounts of the running directory, one per line in lower case.
ad_live_ids() {
  local list
  list=$(kubectl -n "$NS" exec -i "$AD_POD" -c samba-ad -- bash -c \
    "ldbsearch -H $AD_DATA/private/sam.ldb '(&(objectCategory=person)(objectClass=user))' objectGUID 2>/dev/null" </dev/null |
    sed -n 's/^objectGUID: //p' | tr 'A-Z' 'a-z') || return 1
  [ -n "$list" ] || return 1
  printf '%s\n' "$list"
}

# The directory object ids that Keycloak holds, from a dump of its database on stdin: the attribute LDAP_ID of every user
# imported from the directory, one per line in lower case. Nothing else of the dump is printed.
kc_dump_staff_ids() {
  pg_exec 'pg_restore --data-only -t user_attribute -f -' |
    awk -F'\t' '/^COPY .*user_attribute \(.*\) FROM stdin;$/ {
        header = $0; sub(/^COPY [^(]*\(/, "", header); sub(/\) FROM stdin;$/, "", header)
        n = split(header, columns, ", "); name = 0; value = 0
        for (i = 1; i <= n; i++) { if (columns[i] == "name") name = i; if (columns[i] == "value") value = i }
        copying = 1; next }
      copying && $0 == "\\." { copying = 0; next }
      copying && name && value && $name == "LDAP_ID" { print tolower($value) }'
}

# kc_remove_imported_users <realm>: removes from Keycloak the users imported from the directory (provider yawar-ad), with
# its admin CLI inside its pod and the administrator of its Secret. They are imported again at their next sign-in, with
# new Keycloak ids. Nothing is printed.
kc_remove_imported_users() {
  # shellcheck disable=SC2016 # expanded inside the container
  kubectl -n "$NS" exec -i deployment/keycloak -c keycloak -- bash -c '
    set -e
    config=$(mktemp)
    trap "rm -f \"$config\"" EXIT
    export KC_CLI_PASSWORD=$KC_BOOTSTRAP_ADMIN_PASSWORD
    kcadm() { /opt/keycloak/bin/kcadm.sh "$@" --config "$config"; }
    kcadm config credentials --server "http://localhost:${KC_HTTP_PORT:-8080}${KC_HTTP_RELATIVE_PATH:-}" --realm master \
      --user "$KC_BOOTSTRAP_ADMIN_USERNAME" >/dev/null 2>&1
    provider=$(kcadm get components -r "$1" -q name=yawar-ad --fields id --format csv --noquotes 2>/dev/null | head -n1)
    [ -n "$provider" ]
    kcadm create "user-storage/$provider/remove-imported-users" -r "$1" >/dev/null 2>&1' _ "$1" </dev/null
}

# A bind over LDAPS as the account of Keycloak (svc.keycloak), inside the pod of Samba AD; its password on stdin.
ad_bind() {
  kubectl -n "$NS" exec -i "$AD_POD" -c samba-ad -- bash -c "LDAPTLS_CACERT=$AD_DATA/tls/ca.pem ldapsearch -LLL -x -H ldaps://samba-ad:636 -D 'svc.keycloak@yawar.lab' -y /dev/stdin -b 'OU=Servicios,OU=Yawar,DC=yawar,DC=lab' '(sAMAccountName=svc.keycloak)' dn 2>/dev/null | grep -q '^dn: '"
}

# The directory of a backup holds the password that the bind account of Keycloak had then; Keycloak binds with
# SVC_KEYCLOAK of the Secret of this cluster (the realm is applied with it). If they differ, the account is set to the
# one of the cluster. Only this service account: the people keep the passwords of the backup. Nothing is printed.
ad_bind_ensure() {
  local password
  password=$(secret samba-ad-secrets SVC_KEYCLOAK) || return 1
  if printf '%s' "$password" | ad_bind; then
    echo "directory: the bind account of Keycloak accepts the password of this cluster"
    return 0
  fi
  printf '%s\n%s\n' "$password" "$password" |
    kubectl -n "$NS" exec -i "$AD_POD" -c samba-ad -- samba-tool user setpassword svc.keycloak >/dev/null 2>&1 &&
    printf '%s' "$password" | ad_bind ||
    { echo "directory: the bind account of Keycloak does not accept the password of this cluster and could not be set to it" >&2; return 1; }
  echo "directory: the bind account of Keycloak had the password of the backup; it was set to the one of this cluster"
}

# Workload that writes to the database of a service: n8n is a StatefulSet, the others are Deployments.
# Where the data of this cluster comes from (YAW-364, node-data-state.sh): the key origin of the ConfigMap yawar-data.
data_origin() { kubectl -n "$NS" get configmap yawar-data --ignore-not-found -o 'jsonpath={.data.origin}'; }
data_origin_set() { # <origin>
  [[ $1 =~ ^(pending|existing|seed|backup:[A-Za-z0-9._/-]+)$ ]] || { echo "unexpected origin of the data" >&2; return 1; }
  kubectl -n "$NS" create configmap yawar-data "--from-literal=origin=$1" "--from-literal=since=$(date -u +%Y-%m-%dT%H:%M:%SZ)" \
    --dry-run=client -o yaml | kubectl -n "$NS" apply -f - >/dev/null
}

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
