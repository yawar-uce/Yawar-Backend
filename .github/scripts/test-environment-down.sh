#!/usr/bin/env bash
# Tests of the shutdown of an environment (YAW-363): the node script that closes the ways in and waits for the brokers to
# drain (fake kubectl), the checks of the runner before and after the backup (fake aws and gh), and the order of the
# steps of environment-down.yml: the root of the environment is destroyed only after the backup was verified in the
# bucket, and the persistent root never.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export FAKE=$work
mkdir -p "$work/bin" "$work/s3" "$work/k8s"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }
in_order() { # <action>...: each among the actions, after the one before
  local last=0 line action
  for action in "$@"; do
    line=$(grep -n -- "$action" "$work/actions" 2>/dev/null | cut -d: -f1 | awk -v last="$last" '$1 > last { print; exit }')
    [ -n "$line" ] || return 1
    last=$line
  done
}

# The workloads are files of $FAKE/k8s: <kind>.<name> holds the replicas, <kind>.<name>.saved the annotation. The answers
# of RabbitMQ are the files $FAKE/queues.<n>, one per question (the last one repeats); the ones of Kafka, $FAKE/kafka.
cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = -n ] && shift 2
case "$1" in
  get)
    # Where the data of the cluster comes from (ConfigMap yawar-data, YAW-364): the file configmap.yawar-data.
    if [ "$2" = configmap ]; then cat "$FAKE/k8s/configmap.$3" 2>/dev/null || true; exit 0; fi
    if [ "$3" = -o ]; then # the list of a kind
      for file in "$FAKE/k8s/$2".*; do
        case $file in *.saved | *'*') ;; *) echo "$2.apps/${file##*/"$2".}" ;; esac
      done
      exit 0
    fi
    file=$FAKE/k8s/$2.$3
    [ -f "$file" ] || exit 0
    case "$*" in
      *"-o name"*) echo "$2/$3" ;;
      *) printf '%s|%s' "$(cat "$file")" "$(cat "$file.saved" 2>/dev/null || true)" ;;
    esac ;;
  annotate)
    case $4 in
      *=*) echo "${4#*=}" >"$FAKE/k8s/$2.$3.saved" ;;
      *-) rm -f "$FAKE/k8s/$2.$3.saved" ;;
    esac ;;
  scale) echo "scale $3 $4" >>"$FAKE/actions"; echo "${4#--replicas=}" >"$FAKE/k8s/$2.$3" ;;
  exec)
    case $2 in
      n8n-0) echo "export n8n" >>"$FAKE/actions"; echo '[{"name":"donor notifications"}]' ;;
      statefulset/rabbitmq)
        [ -z "${RABBIT_DOWN:-}" ] || { echo "Error: unable to perform an operation on node" >&2; exit 69; }
        n=$(cat "$FAKE/asked" 2>/dev/null || echo 0)
        n=$((n + 1))
        echo "$n" >"$FAKE/asked"
        while [ "$n" -gt 1 ] && [ ! -f "$FAKE/queues.$n" ]; do n=$((n - 1)); done
        cat "$FAKE/queues.$n" ;;
      statefulset/kafka) cat "$FAKE/kafka" ;;
      *) echo "unexpected exec: $*" >&2; exit 1 ;;
    esac ;;
  *) echo "unexpected kubectl call: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin/kubectl"

cluster() { # a running environment: two replicas of the gateway, one of the web, the sensors; no simulator
  rm -rf "$work/k8s" "$work/actions" "$work/asked" "$work"/queues.*
  mkdir -p "$work/k8s"
  echo 2 >"$work/k8s/deployment.api-gateway"
  echo 1 >"$work/k8s/deployment.web"
  echo 1 >"$work/k8s/statefulset.mosquitto"
  echo 1 >"$work/k8s/statefulset.kafka"
  echo 2 >"$work/k8s/deployment.ms-donors"
  echo 1 >"$work/k8s/deployment.ms-cold-chain"
  echo 1 >"$work/k8s/deployment.keycloak"
  echo 1 >"$work/k8s/statefulset.n8n"
  echo 1 >"$work/k8s/pod.n8n-0"
  printf 'donors.events\t0\nn8n.donor-registered\t0\n' >"$work/queues.1"
  cat >"$work/kafka" <<'OUT'

GROUP           TOPIC              PARTITION  CURRENT-OFFSET  LOG-END-OFFSET  LAG  CONSUMER-ID  HOST  CLIENT-ID
ms-cold-chain   coldchain.readings 0          120             120             0    c-1          /10.0.0.1  c
ms-cold-chain   coldchain.readings 1          -               0               -    c-1          /10.0.0.1  c
OUT
}
quiesce() { # <action> [VAR=value...]
  local action=$1
  shift
  env ENVIRONMENT=qa ACTION="$action" SRC_DIR="$root" POLL_S=0 PATH="$work/bin:$PATH" "$@" \
    bash "$root/deploy/aws/node-quiesce.sh" >"$work/log" 2>&1
}
fails() { ! "$@"; }
replicas() { cat "$work/k8s/$1"; }

# --- the node: close the ways in, wait for the brokers
cluster
check "the ways in are closed and the brokers are drained" quiesce stop
check "... the gateway, the web and the sensors have no replicas" bash -c '[ "$1$2$3" = 000 ]' _ \
  "$(replicas deployment.api-gateway)" "$(replicas deployment.web)" "$(replicas statefulset.mosquitto)"
check "... a way in that this environment does not have is skipped" lacks coldchain-simulator "$work/log"
check "... no broker and no database is stopped" bash -c '! grep -q -e kafka -e rabbitmq -e postgres "$1"' _ "$work/actions"
check "... and the services go on, to finish what is on its way" bash -c '[ "$1$2$3" = 211 ]' _ \
  "$(replicas deployment.ms-donors)" "$(replicas deployment.ms-cold-chain)" "$(replicas statefulset.n8n)"
check "... and it says that the brokers are drained" contains "drained" "$work/log"
check "the services are started again with the replicas they had" quiesce start
check "... two of the gateway, one of the others" bash -c '[ "$1$2$3" = 211 ]' _ \
  "$(replicas deployment.api-gateway)" "$(replicas deployment.web)" "$(replicas statefulset.mosquitto)"
check "... and starting again twice changes nothing" quiesce start
check "... (two of the gateway)" test "$(replicas deployment.api-gateway)" = 2

# Whoever shuts the environment down is told what data it had (make env-down prints it, YAW-365).
cluster
echo "backup:backups/qa/qa-20261220T031000Z.tar.gpg" >"$work/k8s/configmap.yawar-data"
check "closing the ways in says where the data of the cluster came from" quiesce stop
check "... the backup it was restored from" contains "data-state: backup:backups/qa/qa-20261220T031000Z.tar.gpg" "$work/log"
cluster
check "a cluster that does not remember it is still shut down" quiesce stop
check "... saying that it is not recorded" contains "data-state: not recorded" "$work/log"

# Messages still in a queue: it waits until they are consumed.
cluster
printf 'donors.events\t7\nn8n.donor-registered\t0\n' >"$work/queues.1"
printf 'donors.events\t2\nn8n.donor-registered\t0\n' >"$work/queues.2"
printf 'donors.events\t0\nn8n.donor-registered\t0\n' >"$work/queues.3"
check "it waits until the queues are empty" quiesce stop
check "... asking RabbitMQ until then" test "$(cat "$work/asked")" = 3

# They never empty: it fails, says what is left and starts everything again.
cluster
printf 'donors.events\t7\nn8n.donor-registered\t0\n' >"$work/queues.1"
check "queues that do not empty in time fail the shutdown" fails quiesce stop DRAIN_TIMEOUT_S=0
check "... saying which queue holds how many messages" contains "queue donors.events: 7 messages" "$work/log"
check "... and everything is started again, with the replicas it had" bash -c '[ "$1$2$3" = 211 ]' _ \
  "$(replicas deployment.api-gateway)" "$(replicas deployment.web)" "$(replicas statefulset.mosquitto)"
check "... after it was closed" in_order "scale api-gateway --replicas=0" "scale api-gateway --replicas=2"
check "... saying so" contains "started again" "$work/log"

# A second run after a failed one that left the ways in closed keeps the replicas of the first.
cluster
quiesce stop || true
check "closing twice keeps the replicas the services had" quiesce stop
quiesce start || true
check "... (two of the gateway)" test "$(replicas deployment.api-gateway)" = 2

# Kafka: a consumer group that is behind.
cluster
sed -i 's/^ms-cold-chain   coldchain.readings 0          120             120             0 /ms-cold-chain   coldchain.readings 0          100             120             20/' "$work/kafka"
check "a Kafka consumer group with lag fails the shutdown" fails quiesce stop DRAIN_TIMEOUT_S=0
check "... saying which group is how far behind" contains "group ms-cold-chain, topic coldchain.readings: lag 20" "$work/log"
cluster
rm "$work/k8s/statefulset.kafka"
: >"$work/kafka"
check "an environment without Kafka needs none" quiesce stop

# A broker that does not answer is not an empty broker.
cluster
check "a RabbitMQ that cannot be asked fails the shutdown" fails quiesce stop DRAIN_TIMEOUT_S=0 RABBIT_DOWN=1
check "... saying so" contains "RabbitMQ could not be asked" "$work/log"
check "... and everything is started again" test "$(replicas deployment.api-gateway)" = 2

# Dead-letter queues never drain by themselves: they do not block, and their messages are named as lost.
cluster
printf 'donors.events\t0\ndonors.events.dlq\t3\n' >"$work/queues.1"
check "messages in a dead-letter queue do not block the shutdown" quiesce stop
check "... but it warns that they are not in the backup" contains "3 messages in dead-letter queues" "$work/log"
check "an unknown action is refused" fails quiesce restart

# --- after the drain and before the backup: the microservices and n8n stop too, and the brokers are asked once more
cluster
quiesce stop
rm -f "$work/actions"
asked_before=$(cat "$work/asked")
check "the microservices and n8n are stopped after the drain" quiesce stop-services N8N_EXPORT_FILE="$work/n8n/workflows.json"
check "... every microservice and n8n have no replicas" bash -c '[ "$1$2$3" = 000 ]' _ \
  "$(replicas deployment.ms-donors)" "$(replicas deployment.ms-cold-chain)" "$(replicas statefulset.n8n)"
check "... nothing else: no broker, no database, not Keycloak" bash -c '! grep -q -e kafka -e rabbitmq -e postgres -e keycloak "$1"' _ "$work/actions"
check "... the workflows of n8n are exported for the backup before it stops" in_order "export n8n" "scale n8n --replicas=0"
check "... into a file only root reads" bash -c 'grep -q "donor notifications" "$1" && [ "$(stat -c %a "$1")" = 600 ]' _ "$work/n8n/workflows.json"
check "... and the brokers are asked once more" test "$(cat "$work/asked")" = "$((asked_before + 1))"
check "... saying that they are still empty" contains "still empty" "$work/log"
rm -f "$work/actions"
check "everything is started again with the replicas it had" quiesce start
check "... two of ms-donors and of the gateway, one of the others" bash -c '[ "$1$2$3$4$5" = 21121 ]' _ \
  "$(replicas deployment.ms-donors)" "$(replicas deployment.ms-cold-chain)" "$(replicas statefulset.n8n)" \
  "$(replicas deployment.api-gateway)" "$(replicas deployment.web)"
check "... the services before the ways in" in_order "scale ms-donors --replicas=2" "scale api-gateway --replicas=2"

# Work that arrived between the drain and the stop: nothing is backed up, everything goes on.
cluster
quiesce stop
printf 'donors.events\t1\n' >"$work/queues.1"
rm -f "$work/actions"
check "a message that arrived after the drain fails the shutdown" fails quiesce stop-services N8N_EXPORT_FILE="$work/n8n/workflows.json"
check "... saying which queue" contains "queue donors.events: 1 messages" "$work/log"
check "... the services and the ways in are started again, with the replicas they had" bash -c '[ "$1$2$3$4" = 2112 ]' _ \
  "$(replicas deployment.ms-donors)" "$(replicas deployment.ms-cold-chain)" "$(replicas statefulset.n8n)" "$(replicas deployment.api-gateway)"
check "... after they were stopped" in_order "scale ms-donors --replicas=0" "scale ms-donors --replicas=2"
check "... saying so" contains "started again" "$work/log"

# --- the runner: the checks before anything is touched, and the backup in the bucket
cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
arg() { local want=$1; shift; while [ $# -gt 1 ]; do [ "$1" = "$want" ] && { echo "$2"; return; }; shift; done; }
case "$1 $2" in
  "sts get-caller-identity") [ -z "${EXPIRED:-}" ] || { echo "ExpiredToken" >&2; exit 254; }; echo 123456789012 ;;
  "ec2 describe-instances") echo i-0123456789abcdef0 ;;
  "ssm get-parameters")
    shift 2
    found=""
    while [ $# -gt 0 ]; do
      case $1 in /yawar/*) if ! grep -qx "${1##*/}" "$FAKE/missing-parameters" 2>/dev/null; then found+="${found:+$'\t'}$1"; fi ;; esac
      shift
    done
    echo "${found:-None}" ;;
  "s3 cp") shift 2; [ "$1" = --only-show-errors ] && shift; cat "$FAKE/s3/${1#s3://*/}" ;;
  "s3api list-objects-v2")
    prefix=$(arg --prefix "$@")
    keys=$(cd "$FAKE/s3" && { find "$prefix" -type f 2>/dev/null || true; } | paste -sd '\t' -)
    echo "${keys:-None}" ;;
  *) echo "unexpected aws call: $*" >&2; exit 1 ;;
esac
EOF
cat >"$work/bin/gh" <<'EOF'
#!/usr/bin/env bash
[ -z "${GH_FAILS:-}" ] || exit 1
cat "$FAKE/last-run" 2>/dev/null || true
EOF
chmod +x "$work/bin/aws" "$work/bin/gh"
down() { # <subcommand> [args]; extra environment in $extra
  env ENVIRONMENT=qa AWS_ACCESS_KEY_ID=key AWS_SECRET_ACCESS_KEY=secret AWS_SESSION_TOKEN=token ADMIN_CIDR=203.0.113.7/32 \
    BACKUP_PASSPHRASE=a-long-passphrase-123 GITHUB_OUTPUT="$work/output" PATH="$work/bin:$PATH" "${extra[@]}" \
    "$root/.github/scripts/environment-down.sh" "$@" >"$work/log" 2>&1
}
extra=()
: >"$work/output"
check "the checks pass with credentials, passphrase and the stable secrets in SSM" down preflight
extra=(EXPIRED=1)
check "expired credentials stop it before anything is touched" fails down preflight
check "... with the message of the deployment" contains "The AWS credentials are expired." "$work/log"
check "... and how to renew them without deploying" contains "make aws-secrets ENV=qa DEPLOY=0" "$work/log"
extra=(BACKUP_PASSPHRASE=)
check "without BACKUP_PASSPHRASE it stops" fails down preflight
check "... naming it" contains "BACKUP_PASSPHRASE" "$work/log"
extra=(BACKUP_PASSPHRASE=short)
check "a passphrase of less than 12 characters stops it" fails down preflight
extra=()
printf 'MQTT_SENSOR_PASSWORD\nsamba-ad-secrets\n' >"$work/missing-parameters"
check "stable secrets that are not in SSM stop it: they would be lost with the cluster" fails down preflight
check "... naming the ones that are missing" bash -c 'grep -q "MQTT_SENSOR_PASSWORD" "$1" && grep -q "samba-ad-secrets" "$1"' _ "$work/log"
check "... and not the ones that are there" lacks "N8N_ENCRYPTION_KEY" "$work/log"
check "... never printing a value: only names are asked" lacks "with-decryption" "$root/.github/scripts/environment-down.sh"
rm -f "$work/missing-parameters"
check "an unknown environment is refused" fails env ENVIRONMENT=dev PATH="$work/bin:$PATH" "$root/.github/scripts/environment-down.sh" preflight

echo "23 2026-12-20T03:10:00Z" >"$work/last-run"
check "the time of the last shutdown is printed" down last-duration
check "... in minutes, with its date" contains "The last shutdown of qa took 23 min (2026-12-20T03:10:00Z)" "$work/log"
: >"$work/last-run"
check "without an earlier shutdown it says so" down last-duration
check "... (no time yet)" contains "No earlier shutdown of qa" "$work/log"
extra=(GH_FAILS=1)
check "a GitHub that cannot be asked does not stop the shutdown" down last-duration
extra=()

# What the backup step prints is read back: the object and its SHA-256, and the rows of each database for the summary.
kept=backups/qa/qa-20261221T030000Z.tar.gpg
mkdir -p "$work/s3/backups/qa"
echo "encrypted backup" >"$work/s3/$kept"
sha=$(sha256sum "$work/s3/$kept" | cut -d' ' -f1)
echo "$sha  qa-20261221T030000Z.tar.gpg" >"$work/s3/$kept.sha256"
cat >"$work/backup.log" <<LOG
database donors_db: 12 tables, 340 rows
database coldchain_db (TimescaleDB 2.32.3): 4 tables, 9000 rows
directory: 14 accounts saved (Samba AD was stopped for the copy and runs again)
SHA256 $sha
Backup kept: s3://yawar-qa-downloads-123456789012/$kept (SHA-256 verified in the bucket). Without the passphrase it cannot be read.
LOG
: >"$work/output"
check "the object and the SHA-256 of the backup are read from its log" down read-backup "$work/backup.log"
check "... as outputs of the step" bash -c 'grep -qx "object=$2" "$1" && grep -qx "sha256=$3" "$1"' _ "$work/output" "$kept" "$sha"
check "... with the rows of each database" contains "database donors_db: 12 tables, 340 rows" "$work/log"
echo "database donors_db: 12 tables, 340 rows" >"$work/short.log"
check "a log without a kept backup fails" fails down read-backup "$work/short.log"

: >"$work/output"
check "the backup is verified in the bucket" down verify "$kept" "$sha"
check "... and only then the step says verified" grep -qx "verified=true" "$work/output"
: >"$work/output"
check "another SHA-256 is not verified" fails down verify "$kept" "$(printf '0%.0s' $(seq 64))"
check "... (no output)" lacks "verified" "$work/output"
check "... saying so" contains "does not have the SHA-256" "$work/log"
check "an object that is not in the bucket is not verified" fails down verify backups/qa/qa-20261222T000000Z.tar.gpg "$sha"
check "... (no output)" lacks "verified" "$work/output"
echo "newer" >"$work/s3/backups/qa/qa-20261223T000000Z.tar.gpg"
check "a backup that is not the latest of the bucket is not verified" fails down verify "$kept" "$sha"
check "... saying so" contains "is not the latest" "$work/log"
rm "$work/s3/backups/qa/qa-20261223T000000Z.tar.gpg"
echo "$(printf '0%.0s' $(seq 64))  x" >"$work/s3/$kept.sha256"
check "a backup whose .sha256 says something else is not verified" fails down verify "$kept" "$sha"

# --- the workflow: the order of its steps and what may run when
workflow=$root/.github/workflows/environment-down.yml
[ -f "$workflow" ] || : >"$work/no-workflow"
[ -f "$workflow" ] || workflow=$work/no-workflow
commands() { grep -vE '^[[:space:]]*#' "$workflow"; } # comments may say a word; no command may
line() { commands | grep -nF -- "$1" | head -n1 | cut -d: -f1; }
sequence() { # <text>...: each one is in the workflow, after the one before
  local last=0 n text
  for text in "$@"; do
    n=$(line "$text")
    [ -n "$n" ] && [ "$n" -gt "$last" ] || return 1
    last=$n
  done
}
step() { commands | awk -v name="      - name: $1" '$0 == name { on = 1; print; next } on && /^      - / { on = 0 } on'; } # <name>
check "environment-down.yml is started by hand, for qa or production" bash -c \
  'grep -q "workflow_dispatch:" "$1" && grep -q "options: \[qa, production\]" "$1" && ! grep -qE "^  (push|schedule|pull_request)" "$1"' _ "$workflow"
check "... in the GitHub environment of the same name" contains 'environment: ${{ inputs.environment }}' "$workflow"
check "... never together with a deployment of that environment" contains 'group: deploy-${{ inputs.environment }}' "$workflow"
check "the steps come in order: checks, ways in closed and drain, backup, verification, destroy" sequence \
  "environment-down.sh last-duration" "environment-down.sh preflight" 'ACTION=stop"' 'ACTION=stop-services"' "STORE=bucket" \
  "environment-down.sh read-backup" "environment-down.sh verify" "plan -destroy" "check-plan environment" 'tf apply -input=false "$plan"'
destroy=$(step "Destroy the root of the environment")
check "the destroy step depends on the verification step" grep -qF "if: \${{ steps.verify.outputs.verified == 'true' }}" <<<"$destroy"
check "... which is the only step that can say verified" test "$(commands | grep -c 'environment-down.sh verify')" = 1
check "... it destroys a checked plan of the root of the environment" bash -c \
  'grep -qF "terraform -chdir=\"infra/terraform/envs/\$ENVIRONMENT\"" <<<"$1" && grep -qF "check-plan environment" <<<"$1"' _ "$destroy"
check "... and is the only step with a destroy" test "$(commands | grep -c -- '-destroy')" = 1
check "no step goes on after a failure" bash -c '! grep -q "continue-on-error" "$1"' _ "$workflow"
after_failure_no_terraform() { # no step with always() or failure() runs Terraform
  commands | awk '/^      - / { if (risky && tf) bad = 1; risky = 0; tf = 0 }
    /always\(\)|failure\(\)/ { risky = 1 } /terraform/ { tf = 1 }
    END { if (risky && tf) bad = 1; exit bad }'
}
check "no step that runs after a failure touches Terraform" after_failure_no_terraform
# (persistent-stack.sh is the script that checks the plan; the root itself is the folder envs/<env>-persistent.)
check "the persistent root never appears in a command of the workflow" bash -c '! grep -vE "^[[:space:]]*#" "$1" | grep -q -- "-persistent"' _ "$workflow"
check "... nor an approval that plans again" bash -c '! grep -q -- "-auto-approve" "$1"' _ "$workflow"
check "a failure after the ways in were closed starts the services again" bash -c \
  'grep -qF "ACTION=start" <<<"$1" && grep -qF "failure()" <<<"$1"' _ "$(step "Start the services again")"
check "... but not once the environment is being destroyed" grep -qF "steps.verify.outputs.verified != 'true'" <<<"$(step "Start the services again")"
check "the scripts are the ones of the branch of the environment" contains 'ref: ${{ inputs.environment }}' "$workflow"

if [ "$failures" -ne 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "all checks passed"
