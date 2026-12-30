#!/usr/bin/env bash
# ms-analytics and its ClickHouse in the chart (YAW-423), without a cluster: helm template and a fake kubectl.
#
# - No environment runs them yet: with the values of qa and of production nothing of them is rendered, and their
#   image is not published.
# - Turned on, the chart renders the service, which reads its Secret, and ClickHouse as a StatefulSet of one node with
#   the entrypoint and the settings of the local stack: an account of its own, never `default`, and a memory limit.
# - The training of the week is asked for by the service itself, on its own schedule: there is no CronJob.
# - create-secrets.sh creates both Secrets, with the same database password in both, and keeps it.
set -euo pipefail
cd "$(dirname "$0")/../.."

chart=deploy/helm/yawar
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
failures=0

pass() { echo "PASS $1"; }
fail() { echo "FAIL $1"; failures=$((failures + 1)); }
check() { # <description> <command...>
  local description=$1
  shift
  if "$@" >/dev/null 2>&1; then pass "$description"; else fail "$description"; fi
}

# charts/ is not committed (.gitignore): the sub-chart is packed here, as node-deploy.sh does before installing.
helm dependency build "$chart" >/dev/null 2>&1 || { echo "FAIL helm dependency build $chart"; exit 1; }

render() { # <file> <values file> <extra arguments...>
  local out=$1 values=$2
  shift 2
  helm template yawar "$chart" -n yawar-test -f "$chart/$values" --set global.publicUrl=https://yawar.example \
    --set global.image.registry=registry.example --set-string global.image.tag=aaaa \
    --set-string web.image.tag=bbbb "$@" >"$out" 2>"$out.err" ||
    { echo "FAIL the chart does not render with $values $*"; grep -v 'walk.go' "$out.err"; exit 1; }
}
object() { # <file> <kind> <name>: that object, every line without its indentation
  awk -v kind="$2" -v name="$3" '
      function flush() { if (k == kind && n == name) printf "%s", doc; doc = k = n = "" }
      /^---/ { flush(); next }
      { line = $0; sub(/^[ -]+/, "", line); doc = doc line "\n" }
      /^kind: / { k = $2 }
      n == "" && /^  name: / { n = $2 }
      END { flush() }' "$1"
}
has() { # <description> <text> <fixed text>
  if grep -qF -- "$3" <<<"$2"; then pass "$1"; else fail "$1: no '$3'"; fi
}
lacks() { # <description> <text> <fixed text>
  if grep -qF -- "$3" <<<"$2"; then fail "$1: it has '$3'"; else pass "$1"; fi
}

# --- no environment runs it yet ---
render "$work/qa" values-qa.yaml
render "$work/prod" values-prod.yaml
# Not the bare word: Grafana has settings named GF_ANALYTICS_*.
ours='ms-analytics|(^|[^_a-z])analytics_|clickhouse'
for environment in qa prod; do
  if grep -Eiq "$ours" "$work/$environment"; then
    fail "nothing of ms-analytics or ClickHouse is rendered with the values of $environment"
    grep -Ein "$ours" "$work/$environment" | head -3
  else
    pass "nothing of ms-analytics or ClickHouse is rendered with the values of $environment"
  fi
done
if .github/scripts/build-images.sh --list | grep -qx ms-analytics; then
  fail "the image of ms-analytics is published although nothing runs it"
else
  pass "the image of ms-analytics is not published"
fi

# --- turned on ---
render "$work/on" values-qa.yaml --set ms-analytics.enabled=true
service=$(object "$work/on" Deployment ms-analytics)
has "on: ms-analytics is deployed" "$service" "kind: Deployment"
has "on: ms-analytics listens on 8089" "$service" "containerPort: 8089"
has "on: ms-analytics reads its Secret" "$service" "name: ms-analytics-secrets"
has "on: ms-analytics is told where ClickHouse is" "$service" 'value: "http://clickhouse:8123"'
has "on: ... and which database is its own" "$service" 'value: "analytics_db"'
has "on: the training of the week is asked for by the service, every day at six" "$service" 'value: "0 0 6 * * *"'
has "on: ... under the name of its setting" "$service" "ANALYTICS_TRAINING_CRON"
has "on: the shortages of the fictitious data stay inside" "$service" "ANALYTICS_DEMO_PUBLISH_SHORTAGES"
has "on: the archive goes to a folder" "$service" "ANALYTICS_ARCHIVE_STORE"
has "on: ... that is a volume" "$service" "mountPath: /var/lib/yawar/archive"
has "on: ms-analytics can write its temporary files" "$service" "mountPath: /tmp"
for secret in ANALYTICS_DB_PASSWORD RABBITMQ_PASSWORD AWS_SECRET_ACCESS_KEY AWS_ACCESS_KEY_ID; do
  lacks "on: $secret is not in the Deployment" "$service" "$secret"
done
if grep -q '^kind: CronJob' "$work/on"; then
  fail "on: no CronJob trains: two replicas and a CronJob would be three who ask"
else
  pass "on: no CronJob trains: the service asks on its own schedule"
fi

database=$(object "$work/on" StatefulSet clickhouse)
has "on: ClickHouse is a StatefulSet" "$database" "kind: StatefulSet"
has "on: ClickHouse is the version the tests run with" "$database" "image: clickhouse/clickhouse-server:26.8.75.5-alpine"
has "on: ClickHouse starts through the entrypoint of the stack" "$database" "/opt/yawar/clickhouse-entrypoint.sh"
has "on: ClickHouse reads its Secret" "$database" "name: clickhouse-secrets"
has "on: ClickHouse creates the database of the service" "$database" "CLICKHOUSE_DB"
has "on: ClickHouse is ready when it answers" "$database" "/ping"
has "on: ClickHouse keeps its data in a volume" "$database" "volumeClaimTemplates:"
has "on: ... at its data directory" "$database" "mountPath: /var/lib/clickhouse"
has "on: ClickHouse does not run as root" "$database" "runAsNonRoot: true"
has "on: ClickHouse has the memory limit its settings are made for" "$database" "memory: 1Gi"
has "on: ClickHouse reads the settings of the server" "$database" "/etc/clickhouse-server/config.d/yawar-small.xml"
has "on: ... and the limits of every query" "$database" "/etc/clickhouse-server/users.d/yawar-small.xml"
for secret in CLICKHOUSE_PASSWORD ANALYTICS_DB_PASSWORD; do
  lacks "on: $secret is only in the Secret of ClickHouse" "$database" "$secret"
done

inside=$(object "$work/on" Service clickhouse)
has "on: ClickHouse has a Service" "$inside" "kind: Service"
has "on: ... for its HTTP interface" "$inside" "port: 8123"
lacks "on: ... and no other port: nothing uses the native protocol" "$inside" "9000"
lacks "on: ... reached only inside the cluster" "$inside" "type: LoadBalancer"

settings=$(object "$work/on" ConfigMap clickhouse-settings)
for file in clickhouse-entrypoint.sh config-yawar-small.xml users-yawar-small.xml; do
  has "on: the ConfigMap has $file" "$settings" "$file: |"
done
# One source: the cluster starts ClickHouse exactly as the local stack and its tests do.
check "the chart's entrypoint is the one of the local stack" \
  cmp -s deploy/local/clickhouse/clickhouse-entrypoint.sh "$chart/files/clickhouse/clickhouse-entrypoint.sh"
check "the chart's server settings are those of the local stack" \
  cmp -s deploy/local/clickhouse/config.d/yawar-small.xml "$chart/files/clickhouse/config-yawar-small.xml"
check "the chart's query limits are those of the local stack" \
  cmp -s deploy/local/clickhouse/users.d/yawar-small.xml "$chart/files/clickhouse/users-yawar-small.xml"
has "on: the entrypoint refuses the account default" "$settings" "not empty and not 'default'"
has "on: the queries have a memory limit" "$settings" "<max_memory_usage>"

# --- create-secrets.sh: a cluster is a directory with one "<secret>.<key>" file per value ---
mkdir -p "$work/bin" "$work/cluster"
cat >"$work/bin/kubectl" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = -n ] && shift 2
case "$1 $2" in
  "get secret")
    name=$3
    if [[ " $* " == *" --ignore-not-found "* && " $* " == *" name "* ]]; then
      if ls "$CLUSTER/$name".* >/dev/null 2>&1; then echo "secret/$name"; fi
    else
      key=$(sed -n 's/.*index \.data "\([^"]*\)".*/\1/p' <<<"$*")
      cat "$CLUSTER/$name.$key" 2>/dev/null || true
    fi ;;
  "create -f" | "replace -f")
    python3 -I -c 'import base64, os, sys
name = None
for line in sys.stdin:
    if line.startswith("  name: "):
        name = line.split()[1]
    elif line.startswith("  ") and ": \"" in line:
        key, value = line.strip().split(": ", 1)
        open(os.path.join(os.environ["CLUSTER"], name + "." + key), "wb").write(base64.b64decode(value.strip("\"")))' ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
FAKE
chmod +x "$work/bin/kubectl"
create_secrets() { env CLUSTER="$work/cluster" PATH="$work/bin:$PATH" "$chart/create-secrets.sh" qa yawar-qa >"$work/out" 2>&1; }
value() { cat "$work/cluster/$1.$2" 2>/dev/null || true; }

check "create-secrets.sh runs on an empty cluster" create_secrets
password=$(value ms-analytics-secrets ANALYTICS_DB_PASSWORD)
check "the account of ms-analytics is analytics_app" test "$(value ms-analytics-secrets ANALYTICS_DB_USER)" = analytics_app
check "its password is long" grep -Eqx '[A-Za-z0-9]{20,}' <<<"$password"
check "ClickHouse creates that account with the same password" test -n "$password" -a "$(value clickhouse-secrets CLICKHOUSE_PASSWORD)" = "$password"
check "... and the same name, which is not default" test "$(value clickhouse-secrets CLICKHOUSE_USER)" = analytics_app
for key in RABBITMQ_PASSWORD CONFIG_SERVER_PASSWORD EUREKA_PASSWORD; do
  check "ms-analytics-secrets has $key" test -n "$(value ms-analytics-secrets "$key")"
done
for key in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY; do
  check "no Secret holds $key" test -z "$(value ms-analytics-secrets "$key")"
done
if [ -n "$password" ] && grep -qF -- "$password" "$work/out"; then fail "a secret is printed"; else pass "nothing secret is printed"; fi
check "create-secrets.sh runs again on that cluster" create_secrets
# With another password ClickHouse, whose account is created once, would refuse the service.
check "the password is kept" test -n "$password" -a "$(value ms-analytics-secrets ANALYTICS_DB_PASSWORD)" = "$password" \
  -a "$(value clickhouse-secrets CLICKHOUSE_PASSWORD)" = "$password"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "ms-analytics and ClickHouse are in the chart, and off."
