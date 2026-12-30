#!/usr/bin/env bash
# Tests of the local stack of the services that have a compose profile of their own (YAW-379): the init script creates
# their database only when it has a password, and the profile starts the service without any other business service.
# Needs docker compose (nothing is started) and python3. psql is a fake that writes down what it is asked.
#
# Usage: test-local-stack.sh
set -euo pipefail

cd "$(git rev-parse --show-toplevel)"
init=deploy/local/postgres/init/01-create-databases.sh
tmp=$(mktemp -d)
trap 'rm -rf -- "${tmp:?}"' EXIT
failures=0

ok() { # <name> <command...>
  if "${@:2}"; then echo "PASS $1"; else echo "FAIL $1"; failures=$((failures + 1)); fi
}

mkdir "$tmp/bin"
cat > "$tmp/bin/psql" <<'EOF'
#!/bin/sh
for a in "$@"; do case "$a" in db=* | usr=*) printf '%s ' "$a" ;; esac; done >> "$PSQL_LOG"
echo >> "$PSQL_LOG"
cat > /dev/null
EOF
chmod +x "$tmp/bin/psql"

run_init() { # <log> [VAR=value...]: the init script with the variables every stack has, plus these
  : > "$1"
  env -i PATH="$tmp/bin:$PATH" PSQL_LOG="$1" POSTGRES_USER=admin \
    DONORS_DB_NAME=donors_db DONORS_DB_USER=donors_app DONORS_DB_PASSWORD=x \
    KEYCLOAK_DB_NAME=keycloak_db KEYCLOAK_DB_USER=keycloak_app KEYCLOAK_DB_PASSWORD=x "${@:2}" sh "$init"
}

cp deploy/local/.env.example "$tmp/env"
profile() { # <profile>: the compose model with only that profile, as JSON
  docker compose --env-file "$tmp/env" -f deploy/local/compose.yaml --profile "$1" config --format json
}

service() { # <service> <PREFIX> <database> <port>
  local s=$1 p=$2 db=$3 port=$4 app=${3%_db}_app out
  run_init "$tmp/with" "${p}_DB_PASSWORD=x" > "$tmp/out"
  ok "$s: with a password the init script creates $db for $app, once" \
    test "$(grep -cx "db=$db usr=$app " "$tmp/with")" = 1
  run_init "$tmp/without" > "$tmp/out"
  ok "$s: without a password $db is skipped, and says so" grep -q "^$db skipped" "$tmp/out"
  ok "$s: without a password the other databases are still created" grep -q "db=keycloak_db" "$tmp/without"
  ok "$s: .env.example only has a dummy password" grep -qx "${p}_DB_PASSWORD=change-me-${s#ms-}" deploy/local/.env.example

  if ! profile "${s#ms-}" > "$tmp/model.json" 2> "$tmp/err"; then
    echo "FAIL $s: the profile ${s#ms-} is not valid: $(tail -1 "$tmp/err")"
    failures=$((failures + 1))
    return
  fi
  ok "$s: its profile starts it alone, on 127.0.0.1:$port, with its database and a memory limit" \
    python3 - "$tmp/model.json" "$s" "$p" "$db" "$port" <<'EOF'
import json, sys
path, name, prefix, database, port = sys.argv[1:]
services = json.load(open(path))["services"]
business = {"ms-donors", "ms-appointments", "ms-inventory", "ms-distribution", "ms-cold-chain", "ms-traceability",
            "ms-notifications", "ms-campaigns"}
problems = []
if name not in services:
    sys.exit(f"  {name} is not in its profile")
others = sorted(business & set(services) - {name})
if others:
    problems.append(f"other business services start too: {others}")
me = services[name]
if business & set(me["depends_on"]):
    problems.append("it depends on another business service")
if [(p["host_ip"], p["published"], p["target"]) for p in me["ports"]] != [("127.0.0.1", port, int(port))]:
    problems.append(f"ports {me['ports']}")
if me["environment"].get(prefix + "_DB_NAME") != database:
    problems.append("no database name")
if not me.get("mem_limit"):
    problems.append("no memory limit")
if port not in " ".join(me["healthcheck"]["test"]):
    problems.append("the health check looks at another port")
if problems:
    sys.exit("  " + "; ".join(problems))
EOF
}

service ms-traceability TRACEABILITY traceability_db 8087
service ms-notifications NOTIFICATIONS notifications_db 8086
# Its emails stay in Mailpit and no bot is configured unless somebody writes a token in deploy/local/.env.
ok "ms-notifications: uses Redis and Mailpit, and has no bot token of its own" python3 - "$tmp/model.json" <<'EOF'
import json, sys
me = json.load(open(sys.argv[1]))["services"].get("ms-notifications", {"environment": {}, "depends_on": {}})
env, problems = me["environment"], []
if env.get("REDIS_HOST") != "redis" or env.get("NOTIFICATIONS_SMTP_HOST") != "mailpit":
    problems.append("Redis or Mailpit is not set")
if not {"redis", "mailpit"} <= set(me["depends_on"]):
    problems.append("it does not wait for Redis and Mailpit")
if env.get("NOTIFICATIONS_TELEGRAM_BOT_TOKEN") != "":
    problems.append("the bot token must be there and empty")
if problems:
    sys.exit("  " + "; ".join(problems))
EOF

# Who the donor is told to call and how long before an appointment they are reminded are settings of the environment:
# deploy/local/.env decides them, with an example and the 24 hours of the service when it says nothing.
cp "$tmp/env" "$tmp/env-own"
printf '%s\n' 'NOTIFICATIONS_BLOOD_BANK_CONTACT="Banco de prueba, 02 111 1111, prueba@example.test"' \
  'NOTIFICATIONS_REMINDER_LEAD=5m' >> "$tmp/env-own"
docker compose --env-file "$tmp/env-own" -f deploy/local/compose.yaml --profile notifications config --format json \
  > "$tmp/model-own.json"
ok "ms-notifications: the contact of the blood bank and the lead of the reminders come from .env" \
  python3 - "$tmp/model.json" "$tmp/model-own.json" deploy/local/.env.example <<'EOF'
import json, re, sys
def env(path):
    return json.load(open(path))["services"].get("ms-notifications", {"environment": {}})["environment"]
default, own, example = env(sys.argv[1]), env(sys.argv[2]), open(sys.argv[3]).read()
problems = []
if own.get("NOTIFICATIONS_BLOOD_BANK_CONTACT") != "Banco de prueba, 02 111 1111, prueba@example.test":
    problems.append("the contact of .env does not reach the service: %r" % own.get("NOTIFICATIONS_BLOOD_BANK_CONTACT"))
if own.get("NOTIFICATIONS_REMINDER_LEAD") != "5m":
    problems.append("the lead of .env does not reach the service: %r" % own.get("NOTIFICATIONS_REMINDER_LEAD"))
if "example.com" not in default.get("NOTIFICATIONS_BLOOD_BANK_CONTACT", ""):
    problems.append("without a value the contact is not the example")
if default.get("NOTIFICATIONS_REMINDER_LEAD") != "24h":
    problems.append("without a value the lead is not 24h: %r" % default.get("NOTIFICATIONS_REMINDER_LEAD"))
for name in ("NOTIFICATIONS_BLOOD_BANK_CONTACT", "NOTIFICATIONS_REMINDER_LEAD"):
    if not re.search(r"^# ?%s=" % name, example, re.M):
        problems.append(".env.example does not name %s (commented out: it is optional)" % name)
if problems:
    sys.exit("  " + "; ".join(problems))
EOF

# ms-campaigns (YAW-406): its database is MongoDB, in a container of its own. A replica set of one node (transactions need
# one) with authentication, a small memory limit and the smallest cache, and a profile that starts no other business service.
ok "ms-campaigns: .env.example only has dummy passwords for MongoDB" sh -c \
  'grep -qx "MONGO_ADMIN_PASSWORD=change-me-mongo-admin" "$0" && grep -qx "CAMPAIGNS_DB_PASSWORD=change-me-campaigns" "$0"' \
  deploy/local/.env.example
if profile campaigns > "$tmp/campaigns.json" 2> "$tmp/err"; then
  ok "ms-campaigns: its profile starts it alone, on 127.0.0.1:8088, with MongoDB, RabbitMQ and the platform services" \
    python3 - "$tmp/campaigns.json" <<'EOF'
import json, sys
services = json.load(open(sys.argv[1]))["services"]
business = {"ms-donors", "ms-appointments", "ms-inventory", "ms-distribution", "ms-cold-chain", "ms-traceability",
            "ms-notifications", "ms-campaigns"}
if "ms-campaigns" not in services:
    sys.exit("  ms-campaigns is not in its profile")
me, problems = services["ms-campaigns"], []
others = sorted(business & set(services) - {"ms-campaigns"})
if others:
    problems.append(f"other business services start too: {others}")
if not {"mongodb", "rabbitmq", "config-server", "discovery-service"} <= set(me["depends_on"]):
    problems.append(f"it waits for {sorted(me['depends_on'])}")
if any(d.get("condition") != "service_healthy" for d in me["depends_on"].values()):
    problems.append("it does not wait until its dependencies are healthy")
if [(p["host_ip"], p["published"], p["target"]) for p in me["ports"]] != [("127.0.0.1", "8088", 8088)]:
    problems.append(f"ports {me['ports']}")
env = me["environment"]
if env.get("CAMPAIGNS_DB_HOST") != "mongodb" or env.get("CAMPAIGNS_DB_NAME") != "campaigns_db":
    problems.append("the database host or name is not set")
if env.get("CAMPAIGNS_DB_PASSWORD") != "change-me-campaigns":
    problems.append("the password of .env does not reach the service")
if not me.get("mem_limit"):
    problems.append("no memory limit")
if "8088" not in " ".join(me["healthcheck"]["test"]):
    problems.append("the health check looks at another port")
if problems:
    sys.exit("  " + "; ".join(problems))
EOF
  ok "mongodb: a pinned image, 512 MB, the port on 127.0.0.1 only, its data in a volume, and both accounts" \
    python3 - "$tmp/campaigns.json" <<'EOF'
import json, re, sys
db = json.load(open(sys.argv[1]))["services"].get("mongodb")
if db is None:
    sys.exit("  there is no mongodb service in the profile")
problems = []
if not re.fullmatch(r"mongo:\d+\.\d+\.\d+", db.get("image", "")):
    problems.append(f"image {db.get('image')!r} is not an exact version")
if str(db.get("mem_limit")) != str(512 * 1024 * 1024):
    problems.append(f"mem_limit {db.get('mem_limit')}")
if [(p["host_ip"], p["published"], p["target"]) for p in db.get("ports", [])] != [("127.0.0.1", "27017", 27017)]:
    problems.append(f"ports {db.get('ports')}")
if not any(v.get("type") == "volume" and v.get("target") == "/data/db" for v in db.get("volumes", [])):
    problems.append("the data are not in a named volume")
env = db.get("environment", {})
if env.get("MONGO_INITDB_ROOT_PASSWORD") != "change-me-mongo-admin" or env.get("CAMPAIGNS_DB_PASSWORD") != "change-me-campaigns":
    problems.append("the passwords of .env do not reach MongoDB")
if not db.get("healthcheck"):
    problems.append("no health check")
if problems:
    sys.exit("  " + "; ".join(problems))
EOF
else
  echo "FAIL ms-campaigns: the profile campaigns is not valid: $(tail -1 "$tmp/err")"
  failures=$((failures + 1))
fi
# An .env written before this service has none of its variables: every profile must still be read, and MongoDB must
# refuse to start with an empty password instead of starting open.
grep -v -e '^MONGO_' -e '^CAMPAIGNS_' deploy/local/.env.example > "$tmp/env-old"
ok "ms-campaigns: an .env without its variables still serves the other profiles" sh -c \
  'docker compose --env-file "$0" -f deploy/local/compose.yaml --profile platform --profile notifications --profile campaigns config --format json > /dev/null 2>&1 && ! grep -q -e "^MONGO_" -e "^CAMPAIGNS_" "$0"' \
  "$tmp/env-old"
entry=deploy/local/mongodb/mongodb-entrypoint.sh
# The entrypoint of the image and the shell of MongoDB are fakes: the first writes down how it was called.
cat > "$tmp/bin/docker-entrypoint.sh" <<'EOF'
#!/bin/sh
echo "$@" > "$ENTRY_LOG"
EOF
cat > "$tmp/bin/mongosh" <<'EOF'
#!/bin/sh
exit 0
EOF
chmod +x "$tmp/bin/docker-entrypoint.sh" "$tmp/bin/mongosh"
start_mongodb() { # <empty folder> [VAR=value...]: the entrypoint, with its log and its key file in that folder
  env -i PATH="$tmp/bin:$PATH" ENTRY_LOG="$1/entry.log" MONGODB_KEY_FILE="$1/keyfile" "${@:2}" sh "$entry" \
    > "$1/out" 2>&1
}
refuses() { # [VAR=value...]: exit status 64 and MongoDB never started
  local folder status=0
  folder=$(mktemp -d -p "$tmp")
  start_mongodb "$folder" "$@" || status=$?
  [ "$status" = 64 ] && [ ! -e "$folder/entry.log" ]
}
ok "mongodb: without the administrator password it does not start" refuses CAMPAIGNS_DB_PASSWORD=x
ok "mongodb: without the password of ms-campaigns it does not start" refuses MONGO_INITDB_ROOT_PASSWORD=x
started=$(mktemp -d -p "$tmp")
ok "mongodb: with both passwords it starts" \
  start_mongodb "$started" MONGO_INITDB_ROOT_PASSWORD=x CAMPAIGNS_DB_PASSWORD=y
ok "mongodb: as the replica set rs0, with a key file and the smallest cache" grep -q -- \
  "^mongod .*--replSet rs0 .*--keyFile $started/keyfile .*--wiredTigerCacheSizeGB 0.25" "$started/entry.log"
ok "mongodb: the key file can be read by its owner only" sh -c '[ "$(stat -c %a "$0" 2>/dev/null)" = 400 ]' \
  "$started/keyfile"
# A container that restarts still has the key file of its last start, read-only.
ok "mongodb: it starts again when the key file of the last start is still there" \
  start_mongodb "$started" MONGO_INITDB_ROOT_PASSWORD=x CAMPAIGNS_DB_PASSWORD=y
ok "mongodb: the key depends on the administrator password and on nothing else" sh -c \
  'a=$(cat "$0/keyfile") && "$@" && [ -n "$a" ] && [ "$a" != "$(cat "$0/keyfile")" ]' \
  "$started" env -i PATH="$tmp/bin:$PATH" ENTRY_LOG="$started/entry.log" MONGODB_KEY_FILE="$started/keyfile" \
  MONGO_INITDB_ROOT_PASSWORD=another CAMPAIGNS_DB_PASSWORD=y sh "$entry"

ok "the chart creates the databases with the same script" \
  cmp -s "$init" deploy/helm/yawar/files/postgres/01-create-databases.sh

if [ "$failures" -gt 0 ]; then echo "$failures failed"; exit 1; fi
echo "all passed"
