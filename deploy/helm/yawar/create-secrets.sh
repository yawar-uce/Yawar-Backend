#!/usr/bin/env bash
# Creates the Kubernetes Secrets of the chart deploy/helm/yawar in a namespace, once: an existing Secret is not
# changed (except the ones filled from the variables below), and passwords shared by several Secrets are read back. Passwords are generated
# here, travel only on stdin and are never printed.
#
# Usage: create-secrets.sh <qa|production> [namespace]          (default namespace: yawar-<environment>)
# Env:   KUBE_CONTEXT      kubectl context (default: the current one)
#        CONFIG_GIT_TOKEN  read-only token of the config repository, stored when config-server-secrets is created
#        SMTP_USER, SMTP_PASSWORD [, SMTP_FROM]   Gmail account: creates or replaces n8n-smtp (the email of n8n,
#                          sent from SMTP_USER) and, in production, keycloak-smtp (sent from SMTP_FROM if set).
#                          Required in production while those Secrets do not exist.
#        DONORS_BLOOD_TYPE_KEY   key of the blood types (GitHub secret of the environment); without it (kind) the
#                          cluster generates one once. A value different from the cluster's stops the script.
#        DONORS_KEYCLOAK_CLIENT_SECRET   secret of the Keycloak client ms-donors (GitHub secret of the environment),
#                          letters and digits; without it (kind) the cluster's is kept or one is generated.
#        NOTIFICATIONS_TELEGRAM_BOT_TOKEN, NOTIFICATIONS_TELEGRAM_BOT_NAME   bot of ms-notifications (not the one of n8n);
#                          without them the cluster's is kept, and without any the donors only get email.
#        N8N_ADMIN_EMAIL   who n8n notifies, stored in n8n-smtp (default: SMTP_USER)
#        N8N_OWNER_EMAIL, N8N_OWNER_PASSWORD   login of n8n: stored in n8n-secrets, also when it exists (its encryption
#                          key and broker password are kept). Without them: admin@yawar.lab and a random password, once.
set -euo pipefail

env=${1:-}
case $env in qa | production) ;; *) echo "usage: $0 <qa|production> [namespace]" >&2; exit 2 ;; esac
ns=${2:-yawar-$env}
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
traceability_db=$(keep ms-traceability-secrets TRACEABILITY_DB_PASSWORD "$(random)")
notifications_db=$(keep ms-notifications-secrets NOTIFICATIONS_DB_PASSWORD "$(random)")
rabbit=$(keep rabbitmq-secrets RABBITMQ_DEFAULT_PASS "$(random)")
redis=$(keep redis-secrets REDIS_PASSWORD "$(random)")
config=$(keep config-server-secrets CONFIG_SERVER_PASSWORD "$(random)")
config_admin=$(keep config-server-secrets CONFIG_ADMIN_PASSWORD "$(random)")
eureka=$(keep discovery-service-secrets EUREKA_PASSWORD "$(random)")
keycloak_admin=$(keep keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD "$(random)")
# The encryption key must never change: n8n could not read its stored credentials any more.
n8n_key=$(keep n8n-secrets N8N_ENCRYPTION_KEY "$(random)")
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
mqtt_ingestor=$(keep mosquitto-secrets MQTT_INGESTOR_PASSWORD "$(random)")
mqtt_sensor=$(keep mosquitto-secrets MQTT_SENSOR_PASSWORD "$(random)")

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

if exists samba-ad-secrets; then
  echo "secret samba-ad-secrets: kept"
else
  svc=$(ad_password)
  passwords="SVC_KEYCLOAK=$svc"
  while IFS=';' read -r user _; do
    case $user in '' | \#*) continue ;; esac
    key=${user//./_}
    passwords+=$'\n'"${key^^}=$(ad_password)"
  done <"$users_csv"
  create samba-ad-secrets AD_ADMIN_PASSWORD "$(ad_password)" SVC_KEYCLOAK "$svc" passwords.env "$passwords"$'\n'
fi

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
create ms-traceability-secrets TRACEABILITY_DB_USER traceability_app TRACEABILITY_DB_PASSWORD "$traceability_db" \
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

# ms-campaigns and its MongoDB (YAW-412). The contact key hashes the donor ids and must never change: the donors
# invited before would not be recognized, and could be invited again too soon. The passwords are kept too: the
# replica set derives its key file from the one of the administrator, and MongoDB creates the account of the service
# with the one both Secrets share. Letters and digits only: it goes inside a connection string.
campaigns_db=$(keep ms-campaigns-secrets CAMPAIGNS_DB_PASSWORD "$(random)")
campaigns_key=$(keep ms-campaigns-secrets CAMPAIGNS_CONTACT_KEY "$(random)$(random)")
mongo_admin=$(keep mongodb-secrets MONGO_INITDB_ROOT_PASSWORD "$(random)")
upsert mongodb-secrets MONGO_INITDB_ROOT_USERNAME admin MONGO_INITDB_ROOT_PASSWORD "$mongo_admin" \
  CAMPAIGNS_DB_USER campaigns_app CAMPAIGNS_DB_PASSWORD "$campaigns_db"
upsert ms-campaigns-secrets CAMPAIGNS_DB_USER campaigns_app CAMPAIGNS_DB_PASSWORD "$campaigns_db" \
  CAMPAIGNS_CONTACT_KEY "$campaigns_key" RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"

# ms-analytics and its ClickHouse (YAW-423). The password is kept: ClickHouse creates the account once, when its data
# directory is empty, with the one both Secrets share. The account is never `default`. No AWS key is stored: the
# archive in S3, when it is turned on, uses the role of the machine.
analytics_db=$(keep ms-analytics-secrets ANALYTICS_DB_PASSWORD "$(random)")
upsert clickhouse-secrets CLICKHOUSE_USER analytics_app CLICKHOUSE_PASSWORD "$analytics_db"
upsert ms-analytics-secrets ANALYTICS_DB_USER analytics_app ANALYTICS_DB_PASSWORD "$analytics_db" \
  RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"

# ms-notifications (YAW-392). The key encrypts the contacts and must never change: they could not be read any more. The bot
# can be added or replaced. Only production writes to real mailboxes; qa keeps the in-cluster Mailpit.
contact_key=$(keep ms-notifications-secrets NOTIFICATIONS_CONTACT_KEY "$(random)$(random)")
bot_token=${NOTIFICATIONS_TELEGRAM_BOT_TOKEN:-$(keep ms-notifications-secrets NOTIFICATIONS_TELEGRAM_BOT_TOKEN "")}
bot_name=${NOTIFICATIONS_TELEGRAM_BOT_NAME:-$(keep ms-notifications-secrets NOTIFICATIONS_TELEGRAM_BOT_NAME "")}
mail=(NOTIFICATIONS_SMTP_HOST mailpit NOTIFICATIONS_SMTP_PORT 1025)
if [ "$env" = production ]; then
  mail=(NOTIFICATIONS_SMTP_HOST "$(keep keycloak-smtp KC_SMTP_HOST "")" NOTIFICATIONS_SMTP_PORT "$(keep keycloak-smtp KC_SMTP_PORT "")"
    NOTIFICATIONS_SMTP_USER "$(keep keycloak-smtp KC_SMTP_USER "")"
    NOTIFICATIONS_SMTP_PASSWORD "$(keep keycloak-smtp KC_SMTP_PASSWORD "")"
    NOTIFICATIONS_SMTP_AUTH true NOTIFICATIONS_SMTP_STARTTLS true
    NOTIFICATIONS_MAIL_FROM "Yawar <$(keep keycloak-smtp KC_SMTP_FROM "")>")
fi
upsert ms-notifications-secrets NOTIFICATIONS_DB_USER notifications_app NOTIFICATIONS_DB_PASSWORD "$notifications_db" \
  NOTIFICATIONS_CONTACT_KEY "$contact_key" NOTIFICATIONS_TELEGRAM_BOT_TOKEN "$bot_token" \
  NOTIFICATIONS_TELEGRAM_BOT_NAME "$bot_name" "${mail[@]}" REDIS_PASSWORD "$redis" \
  RABBITMQ_USER yawar RABBITMQ_PASSWORD "$rabbit" \
  CONFIG_SERVER_USER config CONFIG_SERVER_PASSWORD "$config" EUREKA_USER eureka EUREKA_PASSWORD "$eureka"
