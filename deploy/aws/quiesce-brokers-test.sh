#!/usr/bin/env bash
# The drain of node-quiesce.sh against real brokers (YAW-363): a RabbitMQ and a Kafka of the images of the local stack
# run in Docker and answer rabbitmqctl and kafka-consumer-groups.sh themselves, so what the script reads is their real
# output. kubectl is played by Docker: "exec statefulset/rabbitmq" and "exec statefulset/kafka" run in the containers;
# this environment has no way in to close.
#
#   RabbitMQ  a queue with messages blocks, an empty one passes, messages consumed while it waits let it pass, a
#             dead-letter queue does not block (it warns), the queues of another vhost do not count
#   Kafka     no consumer group passes, a group that read everything and has no active members passes, a group that is
#             behind blocks, a group with an active member and no lag passes
#   both      a broker that does not answer blocks
#
# Usage: make quiesce-test      Env: KEEP=1 keeps the containers. Needs Docker and python3.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
umask 077
work=$(mktemp -d)
id=$$
export WORK=$work RABBIT=yawar-qtest-rabbit-$id KAFKA=yawar-qtest-kafka-$id
failures=0
cleanup() {
  if [ -z "${KEEP:-}" ]; then docker rm -f "$RABBIT" "$KAFKA" >/dev/null 2>&1 || true; fi
  rm -rf "$work"
}
trap cleanup EXIT

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$work/log"; }
lacks() { ! grep -qF -- "$1" "$work/log"; }

compose=$root/deploy/local/compose.yaml
rabbit_image=$(sed -n 's/^    image: \(rabbitmq:[^ ]*\).*/\1/p' "$compose" | head -n1)
kafka_image=$(sed -n 's/^    image: \(apache\/kafka:[^ ]*\).*/\1/p' "$compose" | head -n1)
[ -n "$rabbit_image" ] && [ -n "$kafka_image" ] || { echo "images not found in $compose" >&2; exit 1; }
for image in "$rabbit_image" "$kafka_image"; do
  "$root/.github/scripts/retry.sh" 5 15 docker pull --quiet "$image" >/dev/null
done

mkdir "$work/bin"
cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = -n ] && shift 2
case "$1" in
  get) # no way in to close; Kafka is there unless NO_KAFKA
    if [ "$2 $3" = "statefulset kafka" ] && [ -z "${NO_KAFKA:-}" ]; then echo statefulset.apps/kafka; fi ;;
  exec)
    case $2 in
      statefulset/rabbitmq) container=$RABBIT ;;
      statefulset/kafka) container=$KAFKA ;;
      *) echo "unexpected exec: $*" >&2; exit 1 ;;
    esac
    while [ "$1" != -- ]; do shift; done
    shift
    exec docker exec "$container" "$@" ;;
  *) echo "unexpected kubectl call: $*" >&2; exit 1 ;;
esac
EOF
chmod 700 "$work/bin/kubectl"

RABBIT_PASS=$(openssl rand -hex 12)
export RABBIT_PASS # to the container and to the helper by name, never in an argument
docker run -d --name "$RABBIT" --hostname rabbitmq -e RABBITMQ_DEFAULT_USER=test -e RABBITMQ_DEFAULT_PASS="$RABBIT_PASS" \
  -p 127.0.0.1::15672 "$rabbit_image" >/dev/null
docker run -d --name "$KAFKA" --hostname kafka "$kafka_image" >/dev/null
rabbitctl() { docker exec -u rabbitmq "$RABBIT" rabbitmqctl -q "$@"; }
kafka() { local tool=$1; shift; docker exec -i "$KAFKA" "/opt/kafka/bin/$tool" --bootstrap-server localhost:9092 "$@"; }
ready=no
for _ in $(seq 1 60); do
  # As the user of the server: run as root before it starts, the probe would create the Erlang cookie as root.
  if docker exec -u rabbitmq "$RABBIT" rabbitmq-diagnostics -q check_port_connectivity >/dev/null 2>&1 &&
    kafka kafka-broker-api-versions.sh >/dev/null 2>&1 </dev/null; then
    ready=yes
    break
  fi
  sleep 3
done
if [ "$ready" != yes ]; then
  echo "the brokers did not start" >&2
  docker ps -a --filter "name=yawar-qtest-" --format '{{.Names}}: {{.Status}}' >&2
  docker logs --tail 15 "$RABBIT" >&2 || true
  docker logs --tail 15 "$KAFKA" >&2 || true
  exit 1
fi
rabbitctl add_vhost yawar-qa
rabbitctl set_permissions -p yawar-qa test '.*' '.*' '.*' >/dev/null
port=$(docker port "$RABBIT" 15672/tcp | head -n1 | sed 's/.*://')
cat >"$work/rabbit.py" <<'EOF'
import base64, json, os, sys, urllib.parse, urllib.request

port, method, path = sys.argv[1], sys.argv[2], sys.argv[3]
body = sys.argv[4].encode() if len(sys.argv) > 4 else None
request = urllib.request.Request(f"http://localhost:{port}/api{path}", data=body, method=method)
request.add_header("Authorization", "Basic " + base64.b64encode(("test:" + os.environ["RABBIT_PASS"]).encode()).decode())
request.add_header("Content-Type", "application/json")
urllib.request.urlopen(request, timeout=20).read()
EOF
api() { python3 -I "$work/rabbit.py" "$port" "$@"; } # <method> <path> [json]
for _ in $(seq 1 30); do api GET /overview 2>/dev/null && break; sleep 2; done
queue() { api PUT "/queues/$1/$2" '{"durable":true,"arguments":{"x-queue-type":"quorum"}}'; } # <vhost> <name>, as the services declare them
publish() { # <vhost> <queue> <messages>
  local n
  for n in $(seq 1 "$3"); do
    api POST "/exchanges/$1/amq.default/publish" "{\"properties\":{},\"routing_key\":\"$2\",\"payload\":\"m$n\",\"payload_encoding\":\"string\"}"
  done
}
holds() { # <vhost> <queue> <messages>: waits until the broker counts them
  for _ in $(seq 1 30); do
    [ "$(rabbitctl list_queues -p "$1" name messages --no-table-headers | awk -v q="$2" '$1 == q { print $2 }')" = "$3" ] && return 0
    sleep 1
  done
  return 1
}
drain() { # [VAR=value...]: the drain of the node script; no way in exists here
  env ENVIRONMENT=qa ACTION=stop SRC_DIR="$root" POLL_S=1 DRAIN_TIMEOUT_S=0 KUBECONFIG="$work/no-cluster" PATH="$work/bin:$PATH" \
    "$@" bash "$root/deploy/aws/node-quiesce.sh" >"$work/log" 2>&1
}
blocks() { ! drain "$@"; }

# --- RabbitMQ
check "brokers without queues and without consumer groups are drained" drain
check "... (it says so)" contains "drained"
queue yawar-qa donors.events
check "an empty queue passes" drain
publish yawar-qa donors.events 3
holds yawar-qa donors.events 3
check "a queue with messages blocks" blocks
check "... saying which queue holds how many" contains "queue donors.events: 3 messages"
(sleep 4; api DELETE /queues/yawar-qa/donors.events/contents) &
check "messages consumed while it waits let it pass" drain DRAIN_TIMEOUT_S=60
wait
queue yawar-qa donors.events.dlq
publish yawar-qa donors.events.dlq 2
holds yawar-qa donors.events.dlq 2
check "a dead-letter queue with messages does not block" drain
check "... but it warns how many are lost" contains "2 messages in dead-letter queues"
queue %2F other.events
publish %2F other.events 1
holds / other.events 1
check "the queues of another vhost do not count" drain

# --- Kafka
kafka kafka-topics.sh --create --topic coldchain.readings --partitions 2 >/dev/null
produce() { seq 1 "$1" | kafka kafka-console-producer.sh --topic coldchain.readings >/dev/null 2>&1; } # <messages>
consume() { # <group> <messages>: reads them, commits and leaves
  kafka kafka-console-consumer.sh --topic coldchain.readings --group "$1" --from-beginning --max-messages "$2" \
    --timeout-ms 30000 >/dev/null 2>&1 </dev/null
}
produce 5
check "messages nobody has subscribed to do not block" drain
consume ms-cold-chain 5
check "a consumer group that read everything and has no active members passes" drain
check "... and Kafka was really asked" lacks "could not be asked"
produce 4
check "a consumer group that is behind blocks" blocks
check "... saying which group, which topic and how far" contains "group ms-cold-chain, topic coldchain.readings: lag 4"
consume ms-cold-chain 4
check "... and passes once it caught up" drain
docker exec -d "$KAFKA" /opt/kafka/bin/kafka-console-consumer.sh --bootstrap-server localhost:9092 --topic coldchain.readings \
  --group ms-traceability --from-beginning
members() { kafka kafka-consumer-groups.sh --describe --group ms-traceability --members 2>/dev/null | grep -q console-consumer; }
for _ in $(seq 1 30); do members && break; sleep 2; done
check "a consumer group has an active member" members
sleep 6 # its first commit
check "a consumer group with an active member and no lag passes" drain DRAIN_TIMEOUT_S=30
check "an environment without Kafka does not ask for it" drain NO_KAFKA=1

# --- a broker that does not answer is not an empty broker
docker stop -t 5 "$KAFKA" >/dev/null
check "a Kafka that does not answer blocks" blocks
check "... saying so" contains "Kafka could not be asked"
docker stop -t 5 "$RABBIT" >/dev/null
check "a RabbitMQ that does not answer blocks" blocks NO_KAFKA=1
check "... saying so" contains "RabbitMQ could not be asked"

if [ "$failures" -ne 0 ]; then
  echo "--- last output of the drain"
  cat "$work/log"
  echo "$failures check(s) failed"
  exit 1
fi
echo "all checks passed"
