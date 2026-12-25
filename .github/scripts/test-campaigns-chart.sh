#!/usr/bin/env bash
# ms-campaigns and its MongoDB in the chart (YAW-412), without a cluster: helm template and a fake kubectl.
#
# - No environment runs them yet: with the values of qa and of production nothing of them is rendered, and their
#   image is not published.
# - Turned on, the chart renders the service, which reads its Secret, and MongoDB as a StatefulSet that is a replica
#   set of one node with access control, started by the same scripts as the local stack.
# - create-secrets.sh creates both Secrets, with the same database password in both, and never changes the key the
#   donors are hashed with.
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
ours='ms-campaigns|campaigns_|CAMPAIGNS_|mongo'
for environment in qa prod; do
  # Not the bare word: the realm describes the recruitment role as the staff of "campaigns".
  if grep -Eiq "$ours" "$work/$environment"; then
    fail "nothing of ms-campaigns or MongoDB is rendered with the values of $environment"
    grep -Ein "$ours" "$work/$environment" | head -3
  else
    pass "nothing of ms-campaigns or MongoDB is rendered with the values of $environment"
  fi
done
if .github/scripts/build-images.sh --list | grep -qx ms-campaigns; then
  fail "the image of ms-campaigns is published although nothing runs it"
else
  pass "the image of ms-campaigns is not published"
fi

# --- turned on ---
render "$work/on" values-qa.yaml --set ms-campaigns.enabled=true
service=$(object "$work/on" Deployment ms-campaigns)
has "on: ms-campaigns is deployed" "$service" "kind: Deployment"
has "on: ms-campaigns listens on 8088" "$service" "containerPort: 8088"
has "on: ms-campaigns reads its Secret" "$service" "name: ms-campaigns-secrets"
has "on: ms-campaigns is told where MongoDB is" "$service" "CAMPAIGNS_DB_HOST"
has "on: ... by the name of its Service" "$service" 'value: "mongodb"'
has "on: ... and which database is its own" "$service" 'value: "campaigns_db"'
has "on: ms-campaigns does not launch campaigns alone" "$service" "CAMPAIGNS_AUTO_LAUNCH"
for secret in CAMPAIGNS_DB_PASSWORD CAMPAIGNS_CONTACT_KEY CAMPAIGNS_DB_URI RABBITMQ_PASSWORD; do
  lacks "on: $secret is only in the Secret" "$service" "$secret"
done

database=$(object "$work/on" StatefulSet mongodb)
has "on: MongoDB is a StatefulSet" "$database" "kind: StatefulSet"
has "on: MongoDB is the version the tests run with" "$database" "image: mongo:8.0.40"
has "on: MongoDB starts through the entrypoint of the stack" "$database" "/opt/yawar/mongodb-entrypoint.sh"
has "on: MongoDB reads its Secret" "$database" "name: mongodb-secrets"
has "on: the replica set names the pod, which answers before it is ready" "$database" "mongodb-0.mongodb:27017"
has "on: MongoDB is ready when ms-campaigns could work" "$database" "/opt/yawar/mongodb-health.js"
has "on: MongoDB keeps its data in a volume" "$database" "volumeClaimTemplates:"
has "on: MongoDB does not run as root" "$database" "runAsNonRoot: true"
has "on: MongoDB has a memory limit" "$database" "memory: 512Mi"
for secret in MONGO_INITDB_ROOT_PASSWORD CAMPAIGNS_DB_PASSWORD; do
  lacks "on: $secret is only in the Secret of MongoDB" "$database" "$secret"
done

headless=$(object "$work/on" Service mongodb)
has "on: MongoDB has a Service" "$headless" "kind: Service"
has "on: ... headless, so the pod has a name of its own" "$headless" "clusterIP: None"
has "on: ... that answers before the pod is ready" "$headless" "publishNotReadyAddresses: true"

scripts=$(object "$work/on" ConfigMap mongodb-scripts)
for script in mongodb-entrypoint.sh mongodb-setup.sh mongodb-setup.js mongodb-health.js; do
  has "on: the ConfigMap has $script" "$scripts" "$script: |"
  # One source: the cluster starts MongoDB exactly as the local stack and its tests do.
  check "the chart's $script is the one of the local stack" \
    cmp -s "deploy/local/mongodb/$script" "$chart/files/mongodb/$script"
done
has "on: the replica set is started by the script (rs0)" "$scripts" "--replSet rs0"
has "on: with access control (key file)" "$scripts" "--keyFile"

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
contact_key=$(value ms-campaigns-secrets CAMPAIGNS_CONTACT_KEY)
password=$(value ms-campaigns-secrets CAMPAIGNS_DB_PASSWORD)
admin=$(value mongodb-secrets MONGO_INITDB_ROOT_PASSWORD)
check "the key of the contacts has 32 characters or more" test "${#contact_key}" -ge 32
check "the account of ms-campaigns is campaigns_app" test "$(value ms-campaigns-secrets CAMPAIGNS_DB_USER)" = campaigns_app
# It goes inside the connection string: letters and digits only.
check "its password fits in a connection string" grep -Eqx '[A-Za-z0-9]{20,}' <<<"$password"
check "MongoDB creates that account with the same password" test "$(value mongodb-secrets CAMPAIGNS_DB_PASSWORD)" = "$password"
check "... and the same name" test "$(value mongodb-secrets CAMPAIGNS_DB_USER)" = campaigns_app
check "MongoDB has an administrator" test "$(value mongodb-secrets MONGO_INITDB_ROOT_USERNAME)" = admin
check "... with a password of its own" grep -Eqx '[A-Za-z0-9]{20,}' <<<"$admin"
check "... that is not the one of the service" test "$admin" != "$password"
for key in RABBITMQ_PASSWORD CONFIG_SERVER_PASSWORD EUREKA_PASSWORD; do
  check "ms-campaigns-secrets has $key" test -n "$(value ms-campaigns-secrets "$key")"
done
for secret in "$contact_key" "$password" "$admin"; do
  if [ -n "$secret" ] && grep -qF -- "$secret" "$work/out"; then fail "a secret is printed"; else pass "nothing secret is printed"; fi
done
check "create-secrets.sh runs again on that cluster" create_secrets
# With another key the donors invited before would not be recognized; with another password MongoDB would refuse.
check "the key of the contacts is never changed" test -n "$contact_key" -a "$(value ms-campaigns-secrets CAMPAIGNS_CONTACT_KEY)" = "$contact_key"
check "the passwords are kept" test -n "$password" -a "$(value ms-campaigns-secrets CAMPAIGNS_DB_PASSWORD)" = "$password" \
  -a "$(value mongodb-secrets CAMPAIGNS_DB_PASSWORD)" = "$password" -a "$(value mongodb-secrets MONGO_INITDB_ROOT_PASSWORD)" = "$admin"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "ms-campaigns and MongoDB are in the chart, and off."
