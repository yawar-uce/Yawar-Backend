#!/usr/bin/env bash
# Creates the Kubernetes Secrets of the chart deploy/helm/yawar in a namespace, once: an existing Secret is not
# changed (except the ones filled from the variables below), and passwords shared by several Secrets are read back. Passwords are generated
# here, travel only on stdin and are never printed.
#
# Usage: create-secrets.sh <qa|production> [namespace]          (default namespace: yawar-<environment>)
#        create-secrets.sh <qa|production> --ssm-only           only makes sure that the stable secrets are in SSM
#                          (generates the missing ones); no kubectl. The fallback when the node may read SSM but not
#                          write it: run it from a PC with the credentials of the account (docs/DEPLOYMENT.md).
# Env:   KUBE_CONTEXT      kubectl context (default: the current one)
#        CONFIG_GIT_TOKEN  read-only token of the config repository, stored when config-server-secrets is created
#        SMTP_USER, SMTP_PASSWORD [, SMTP_FROM]   Gmail account: creates or replaces n8n-smtp (the email of n8n,
#                          sent from SMTP_USER) and, in production, keycloak-smtp (sent from SMTP_FROM if set).
#                          Required in production while those Secrets do not exist.
#        DONORS_BLOOD_TYPE_KEY   key of the blood types (GitHub secret of the environment); without it (kind) the
#                          cluster generates one once. A value different from the cluster's stops the script.
#        DONORS_KEYCLOAK_CLIENT_SECRET   secret of the Keycloak client ms-donors (GitHub secret of the environment),
#                          letters and digits; without it (kind) the cluster's is kept or one is generated.
#        N8N_ADMIN_EMAIL   who n8n notifies, stored in n8n-smtp (default: SMTP_USER)
#        N8N_OWNER_EMAIL, N8N_OWNER_PASSWORD   login of n8n: stored in n8n-secrets, also when it exists (its encryption
#                          key and broker password are kept). Without them: admin@yawar.lab and a random password, once.
#        SECRETS_STORE     "ssm" on the node of an AWS environment (node-deploy.sh), empty in kind and local runs, which
#                          need no AWS. With ssm the stable secrets (YAW-355) outlive the cluster, which is destroyed and
#                          recreated between lab sessions: the restored data depends on them. Each one is the value of
#                          the Kubernetes Secret if it exists, otherwise the SSM SecureString
#                          /yawar/<environment>/secrets/<name>, otherwise generated here and stored there. The list:
#                          samba-ad-secrets (one JSON object: AD_ADMIN_PASSWORD, SVC_KEYCLOAK, passwords.env),
#                          MQTT_SENSOR_PASSWORD, MQTT_INGESTOR_PASSWORD, N8N_ENCRYPTION_KEY. A value of the cluster that
#                          SSM lacks is copied there; one that differs replaces the one of SSM (the data in use was
#                          written with the cluster's; SSM keeps the previous version) and prints a "::warning::" that
#                          names the secret, which deploy.yml copies to the job summary. If SSM cannot be read, or a
#                          new value cannot be stored, the script stops before any Secret is created; if only the copy
#                          of a value of the cluster fails, it warns and goes on. No other secret touches SSM;
#                          DONORS_BLOOD_TYPE_KEY stays in the GitHub secret.
set -euo pipefail

env=${1:-}
case $env in qa | production) ;; *) echo "usage: $0 <qa|production> [namespace | --ssm-only]" >&2; exit 2 ;; esac
ssm_only=""
if [ "${2:-}" = --ssm-only ]; then
  ssm_only=yes
  set -- "$env"
fi
ns=${2:-yawar-$env}
store=${SECRETS_STORE:-}
[ -z "$ssm_only" ] || store=ssm
case $store in "" | ssm) ;; *) echo "SECRETS_STORE must be ssm or empty" >&2; exit 2 ;; esac
here=$(cd "$(dirname "$0")" && pwd)
users_csv=$here/../../ad/users.csv

k() { kubectl ${KUBE_CONTEXT:+--context "$KUBE_CONTEXT"} -n "$ns" "$@"; }

exists() { local out; out=$(k get secret "$1" --ignore-not-found -o name) || exit 1; [ -n "$out" ]; }

# Value of <key> in <secret> if that Secret exists, otherwise <fallback>.
keep() { # <secret> <key> <fallback>
  local value=""
  if exists "$1"; then
    # "with": a key added later is missing in existing Secrets and must fall back, not stop the script.
    value=$(k get secret "$1" -o "go-template={{with index .data \"$2\"}}{{. | base64decode}}{{end}}")
  fi
  printf '%s' "${value:-$3}"
}

random() { local r; r=$(LC_ALL=C tr -dc 'A-Za-z0-9' </dev/urandom | head -c 24 || true); printf '%s' "$r"; }
ad_password() { printf 'Yw%s-7a' "$(random | head -c 16)"; } # upper, lower, digit, symbol (AD and n8n rules)

manifest() { # <name> KEY VALUE ...
  printf 'apiVersion: v1\nkind: Secret\nmetadata:\n  name: %s\n  labels:\n    app.kubernetes.io/part-of: yawar\ndata:\n' "$1"
  shift
  while [ $# -gt 1 ]; do
    printf '  %s: "%s"\n' "$1" "$(printf '%s' "$2" | base64 | tr -d '\n')"
    shift 2
  done
}

create() { # <name> KEY VALUE ...
  if exists "$1"; then echo "secret $1: kept"; return; fi
  manifest "$@" | k create -f - >/dev/null
  echo "secret $1: created"
}

upsert() { # <name> KEY VALUE ...: creates the Secret or replaces it
  local verb=create
  if exists "$1"; then verb=replace; fi
  manifest "$@" | k "$verb" -f - >/dev/null
  echo "secret $1: ${verb}d"
}

# --- stable secrets (SECRETS_STORE above). Values go to python and to aws on stdin only, never as arguments.
ssm_fail() { echo "stable secret $1: $2 (SSM parameter /yawar/$env/secrets/$1). No Secret was created or changed by this run." >&2; exit 1; }

# Prints the parameter. Status 3: it does not exist; 1: SSM could not be read, which is never taken as "it does not exist".
ssm_get() { # <name>
  local answer
  answer=$(aws ssm get-parameters --names "/yawar/$env/secrets/$1" --with-decryption --output json) || return 1
  printf '%s' "$answer" | python3 -I -c 'import json, sys
found = json.load(sys.stdin)["Parameters"]
if not found:
    sys.exit(3)
sys.stdout.write(found[0]["Value"])'
}

ssm_put() { # <name> <overwrite: true|false>, value on stdin
  python3 -I -c 'import json, sys
json.dump({"Name": sys.argv[1], "Type": "SecureString", "Overwrite": sys.argv[2] == "true", "Value": sys.stdin.read()}, sys.stdout)' \
    "/yawar/$env/secrets/$1" "$2" | aws ssm put-parameter --cli-input-json file:///dev/stdin >/dev/null
}

# Sets $value: the one of the cluster, otherwise the one of SSM, otherwise the output of the generator, stored in SSM.
stable() { # <name> <value of the cluster, or ""> <generator...>
  local name=$1 current=$2 stored="" status=0
  shift 2
  if [ "$store" != ssm ]; then
    value=${current:-$("$@")}
    return
  fi
  stored=$(ssm_get "$name") || status=$?
  case $status in 0 | 3) ;; *) ssm_fail "$name" "SSM could not be read" ;; esac
  if [ -n "$current" ]; then
    value=$current
    # The cluster works with its own value whatever happens to the copy: a failed write here warns, it does not stop.
    if [ -z "$stored" ]; then
      if printf '%s' "$value" | ssm_put "$name" false; then
        echo "stable secret $name: kept from the cluster, copied to SSM"
      else
        echo "::warning::Stable secret $name of $env is only in the cluster: it could not be copied to SSM (/yawar/$env/secrets/$name), so it would be lost if the environment is destroyed. See docs/DEPLOYMENT.md, First deployment."
      fi
    elif [ "$stored" != "$current" ]; then
      if printf '%s' "$value" | ssm_put "$name" true; then
        echo "::warning::Stable secret $name: SSM differs from the cluster. The value of the cluster is kept and SSM (/yawar/$env/secrets/$name) now holds it; the previous one is in the parameter history."
      else
        echo "::warning::Stable secret $name: SSM differs from the cluster and could not be updated (/yawar/$env/secrets/$name). The value of the cluster is kept; a recreated environment would get the other one."
      fi
    else
      echo "stable secret $name: kept from the cluster, same as SSM"
    fi
  elif [ -n "$stored" ]; then
    value=$stored
    echo "stable secret $name: read from SSM"
  else
    value=$("$@")
    [ -n "$value" ] || ssm_fail "$name" "it could not be generated"
    # Not an overwrite: if another run stored one meanwhile this fails, and the next run reads that one.
    printf '%s' "$value" | ssm_put "$name" false ||
      ssm_fail "$name" "the new value could not be stored in SSM. If this role may not write parameters, run 'deploy/helm/yawar/create-secrets.sh $env --ssm-only' with the credentials of the account and deploy again"
    echo "stable secret $name: generated and stored in SSM"
  fi
}

# samba-ad-secrets is one parameter, a JSON object with its three keys: they only make sense together.
samba_pack() { # <administrator password> <bind password> <passwords.env>
  printf '%s\0%s\0%s' "$1" "$2" "$3" | python3 -I -c 'import json, sys
fields = sys.stdin.read().split("\0")
json.dump(dict(zip(("AD_ADMIN_PASSWORD", "SVC_KEYCLOAK", "passwords.env"), fields)), sys.stdout)'
}
samba_field() { # <key>, the JSON object on stdin; fails if the key is missing or empty
  python3 -I -c 'import json, sys
field = json.load(sys.stdin).get(sys.argv[1])
if not isinstance(field, str) or not field:
    sys.exit(1)
sys.stdout.write(field)' "$1" 2>/dev/null
}
samba_new() {
  local svc passwords user key
  svc=$(ad_password)
  passwords="SVC_KEYCLOAK=$svc"
  while IFS=';' read -r user _; do
    case $user in '' | \#*) continue ;; esac
    key=${user//./_}
    passwords+=$'\n'"${key^^}=$(ad_password)"
  done <"$users_csv"
  samba_pack "$(ad_password)" "$svc" "$passwords"
}

# The stable secrets are resolved here, before any Secret is read or created: a failure changes nothing.
# current <secret> <key>: the value of the cluster, or nothing (also with --ssm-only, which uses no cluster).
current() { [ -n "$ssm_only" ] || keep "$1" "$2" ""; }
# The encryption key must never change: n8n could not read its stored credentials any more.
stable N8N_ENCRYPTION_KEY "$(current n8n-secrets N8N_ENCRYPTION_KEY)" random
n8n_key=$value
# The devices outside the cluster keep the password of the sensors, and the ingestor's goes with it.
stable MQTT_INGESTOR_PASSWORD "$(current mosquitto-secrets MQTT_INGESTOR_PASSWORD)" random
mqtt_ingestor=$value
stable MQTT_SENSOR_PASSWORD "$(current mosquitto-secrets MQTT_SENSOR_PASSWORD)" random
mqtt_sensor=$value
# Directory (Samba AD): the restored Keycloak realm binds with SVC_KEYCLOAK, and the staff keep their passwords.
samba="" samba_exists=""
if [ -z "$ssm_only" ] && exists samba-ad-secrets; then
  samba_exists=yes
  samba=$(samba_pack "$(keep samba-ad-secrets AD_ADMIN_PASSWORD "")" "$(keep samba-ad-secrets SVC_KEYCLOAK "")" \
    "$(keep samba-ad-secrets passwords.env "")")
fi
stable samba-ad-secrets "$samba" samba_new
samba=$value
if [ -z "$samba_exists" ]; then # a parameter that is not complete stops here
  ad_admin=$(printf '%s' "$samba" | samba_field AD_ADMIN_PASSWORD) && ad_svc=$(printf '%s' "$samba" | samba_field SVC_KEYCLOAK) &&
    ad_passwords=$(printf '%s' "$samba" | samba_field passwords.env) ||
    ssm_fail samba-ad-secrets "the stored value is not the JSON object with AD_ADMIN_PASSWORD, SVC_KEYCLOAK and passwords.env"
fi
unset samba value
if [ -n "$ssm_only" ]; then
  echo "the stable secrets of $env are in SSM (/yawar/$env/secrets/); no cluster was read or changed"
  exit 0
fi

pg_admin=$(keep postgres-secrets POSTGRES_PASSWORD "$(random)")
donors_db=$(keep postgres-secrets DONORS_DB_PASSWORD "$(random)")
keycloak_db=$(keep postgres-secrets KEYCLOAK_DB_PASSWORD "$(random)")
# Roles of ms-appointments and n8n on PostgreSQL (RDS mode, ADR-050): a Secret of their own, because postgres-secrets of an
# existing cluster is never changed. In RDS mode the ms-appointments pod reads its login from this Secret (secretEnv of
# values-rds.yaml), the same one the Job rds-bootstrap uses, whatever ms-appointments-secrets holds.
appointments_db=$(keep postgres-services APPOINTMENTS_DB_PASSWORD "$(random)")
n8n_db=$(keep postgres-services N8N_DB_PASSWORD "$(random)")
# Roles of ms-inventory and ms-distribution on PostgreSQL: in the Secret of each service, read by its pod and by the database Jobs.
inventory_db=$(keep ms-inventory-secrets INVENTORY_DB_PASSWORD "$(random)")
distribution_db=$(keep ms-distribution-secrets DISTRIBUTION_DB_PASSWORD "$(random)")
rabbit=$(keep rabbitmq-secrets RABBITMQ_DEFAULT_PASS "$(random)")
redis=$(keep redis-secrets REDIS_PASSWORD "$(random)")
config=$(keep config-server-secrets CONFIG_SERVER_PASSWORD "$(random)")
config_admin=$(keep config-server-secrets CONFIG_ADMIN_PASSWORD "$(random)")
eureka=$(keep discovery-service-secrets EUREKA_PASSWORD "$(random)")
keycloak_admin=$(keep keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD "$(random)")
n8n_rabbit=$(keep n8n-secrets N8N_RABBITMQ_PASSWORD "$(random)")
# Encrypts the blood types in donors_db (YAW-42). It must never change: they could not be read any more, so a given
# key that differs from the one of the cluster stops here, before anything is written (YAW-245).
cluster_key=$(keep ms-donors-secrets DONORS_BLOOD_TYPE_KEY "")
if [ -n "${DONORS_BLOOD_TYPE_KEY:-}" ]; then
  if [ "${#DONORS_BLOOD_TYPE_KEY}" -lt 32 ]; then
    echo "DONORS_BLOOD_TYPE_KEY must have at least 32 characters." >&2
    exit 1
  fi
  if [ -n "$cluster_key" ] && [ "$cluster_key" != "$DONORS_BLOOD_TYPE_KEY" ]; then
    echo "DONORS_BLOOD_TYPE_KEY of the environment differs from the key of this cluster, which may already have" \
      "encrypted data: nothing changed. Put the cluster's key in the GitHub secret (docs/DEPLOYMENT.md)." >&2
    exit 1
  fi
fi
blood_key=${DONORS_BLOOD_TYPE_KEY:-${cluster_key:-$(random)$(random)}}
# The ms-donors service account of Keycloak (YAW-41). It can be rotated: a given value replaces the cluster's.
if [ -n "${DONORS_KEYCLOAK_CLIENT_SECRET:-}" ] && ! [[ $DONORS_KEYCLOAK_CLIENT_SECRET =~ ^[A-Za-z0-9]{32,}$ ]]; then
  echo "DONORS_KEYCLOAK_CLIENT_SECRET must be 32 or more letters and digits." >&2
  exit 1
fi
donors_client=${DONORS_KEYCLOAK_CLIENT_SECRET:-$(keep ms-donors-secrets DONORS_KEYCLOAK_CLIENT_SECRET "$(random)$(random)")}
n8n_email=${N8N_OWNER_EMAIL:-$(keep n8n-secrets N8N_OWNER_EMAIL admin@yawar.lab)}
n8n_password=${N8N_OWNER_PASSWORD:-$(keep n8n-secrets N8N_OWNER_PASSWORD "$(ad_password)")}
login_given=${N8N_OWNER_EMAIL:-}${N8N_OWNER_PASSWORD:-}
if [ -n "$login_given" ]; then # checked before anything is written
  N8N_OWNER_EMAIL=$n8n_email N8N_OWNER_PASSWORD=$n8n_password "$here/../../n8n/check-owner.sh"
fi

# Cold chain (ADR-049): TimescaleDB and the two MQTT accounts.
timescale_admin=$(keep timescaledb-secrets POSTGRES_PASSWORD "$(random)")
coldchain_db=$(keep timescaledb-secrets COLDCHAIN_DB_PASSWORD "$(random)")
# The two MQTT passwords and the directory are stable secrets: resolved above.

create postgres-secrets POSTGRES_USER yawar_admin POSTGRES_PASSWORD "$pg_admin" \
  DONORS_DB_NAME donors_db DONORS_DB_USER donors_app DONORS_DB_PASSWORD "$donors_db" \
  KEYCLOAK_DB_NAME keycloak KEYCLOAK_DB_USER keycloak KEYCLOAK_DB_PASSWORD "$keycloak_db"
create postgres-services APPOINTMENTS_DB_NAME appointments_db APPOINTMENTS_DB_USER appointments_app \
  APPOINTMENTS_DB_PASSWORD "$appointments_db" N8N_DB_NAME n8n N8N_DB_USER n8n_app N8N_DB_PASSWORD "$n8n_db"
create rabbitmq-secrets RABBITMQ_DEFAULT_USER yawar RABBITMQ_DEFAULT_PASS "$rabbit"
create redis-secrets REDIS_PASSWORD "$redis"
# The Secret rds-master (RDS master login) is not made here: rds_refresh_master_secret in deploy/aws/node-lib.sh does it at
# every deployment in RDS mode and at every db backup and restore, because RDS rotates that password.
create keycloak-secrets KC_BOOTSTRAP_ADMIN_USERNAME admin KC_BOOTSTRAP_ADMIN_PASSWORD "$keycloak_admin"
create grafana-secrets GF_SECURITY_ADMIN_USER admin GF_SECURITY_ADMIN_PASSWORD "$(random)"
# Password of the read-only database role of the cold-chain dashboard (observability.coldChain.enabled, YAW-244): a Secret of its
# own, because grafana-secrets of an existing cluster is never changed.
create coldchain-grafana-secrets COLDCHAIN_GRAFANA_DB_PASSWORD "$(random)"

create samba-ad-secrets AD_ADMIN_PASSWORD "${ad_admin:-}" SVC_KEYCLOAK "${ad_svc:-}" passwords.env "${ad_passwords:-}"$'\n'

create config-server-secrets CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" \
  CONFIG_ADMIN_USER config-admin CONFIG_ADMIN_PASSWORD "$config_admin" CONFIG_GIT_TOKEN "${CONFIG_GIT_TOKEN:-}" \
  RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit"
create discovery-service-secrets EUREKA_USER eureka EUREKA_PASSWORD "$eureka" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config"
create api-gateway-secrets REDIS_PASSWORD "$redis" RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
create timescaledb-secrets POSTGRES_PASSWORD "$timescale_admin" COLDCHAIN_DB_USER coldchain_app COLDCHAIN_DB_PASSWORD "$coldchain_db"
create mosquitto-secrets MQTT_INGESTOR_USER ms-cold-chain MQTT_INGESTOR_PASSWORD "$mqtt_ingestor" \
  MQTT_SENSOR_USER sensor MQTT_SENSOR_PASSWORD "$mqtt_sensor"
create ms-appointments-secrets APPOINTMENTS_DB_URL jdbc:postgresql://postgres:5432/appointments_db \
  APPOINTMENTS_DB_USER appointments_app APPOINTMENTS_DB_PASSWORD "$appointments_db" RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
create ms-inventory-secrets INVENTORY_DB_USER inventory_app INVENTORY_DB_PASSWORD "$inventory_db" \
  RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
create ms-distribution-secrets DISTRIBUTION_DB_USER distribution_app DISTRIBUTION_DB_PASSWORD "$distribution_db" \
  RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
create ms-cold-chain-secrets COLDCHAIN_DB_USER coldchain_app COLDCHAIN_DB_PASSWORD "$coldchain_db" \
  MQTT_USER ms-cold-chain MQTT_PASSWORD "$mqtt_ingestor" RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
# upsert: a cluster created before YAW-42 gets the new key; the other values are the ones it already had.
upsert ms-donors-secrets DONORS_DB_URL jdbc:postgresql://postgres:5432/donors_db DONORS_DB_USER donors_app \
  DONORS_DB_PASSWORD "$donors_db" RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka" \
  DONORS_BLOOD_TYPE_KEY "$blood_key" DONORS_KEYCLOAK_CLIENT_SECRET "$donors_client"
n8n_secrets=(n8n-secrets N8N_ENCRYPTION_KEY "$n8n_key" N8N_OWNER_EMAIL "$n8n_email"
  N8N_OWNER_PASSWORD "$n8n_password" N8N_RABBITMQ_PASSWORD "$n8n_rabbit")
if [ -n "$login_given" ]; then upsert "${n8n_secrets[@]}"; else create "${n8n_secrets[@]}"; fi

if [ -n "${SMTP_USER:-}" ] && [ -n "${SMTP_PASSWORD:-}" ]; then
  from=${SMTP_FROM:-$SMTP_USER}
  upsert n8n-smtp MAIL_HOST smtp.gmail.com MAIL_PORT 587 MAIL_FROM "$SMTP_USER" MAIL_USER "$SMTP_USER" \
    MAIL_PASSWORD "$SMTP_PASSWORD" MAIL_ADMIN "${N8N_ADMIN_EMAIL:-$SMTP_USER}"
  # The realm of qa keeps the in-cluster Mailpit.
  if [ "$env" = production ]; then
    upsert keycloak-smtp KC_SMTP_HOST smtp.gmail.com KC_SMTP_PORT 587 KC_SMTP_FROM "$from" \
      KC_SMTP_USER "$SMTP_USER" KC_SMTP_PASSWORD "$SMTP_PASSWORD"
  fi
else
  for name in n8n-smtp keycloak-smtp; do
    if [ "$name" = keycloak-smtp ] && [ "$env" != production ]; then continue; fi
    if exists "$name"; then
      echo "secret $name: kept"
    elif [ "$env" = production ]; then
      echo "$name is missing: set SMTP_USER and SMTP_PASSWORD (deploy/keycloak/README.md, \"Production email\")." >&2
      exit 1
    else
      echo "secret $name: not created (SMTP_USER and SMTP_PASSWORD are not set); n8n needs it unless n8n.smtpSecret is empty"
    fi
  done
fi
