#!/usr/bin/env bash
# Runs the cold-chain k6 tests (YAW-242). The make targets of load-tests/load.mk call it; it is not meant to be run by hand.
#
#   coldchain.sh ingest   simulator-driven ingestion in stages, then the integrity check (coldchain-ingest.js)
#   coldchain.sh load|stress|spike   the dashboard script, with the simulator publishing in the background and the same
#                         integrity check afterwards (INGEST=false runs the dashboard script alone, against any gateway)
#   coldchain.sh clean    removes what a killed run left: client, users (coldchain-clean.js) and simulator containers
#
# Why the simulator container and not an xk6 MQTT extension: its count of published readings is exact (every reading it
# counts was acknowledged by the broker at QoS 1, and each has a unique timestamp), it is the same artefact that CI and the
# cluster build, and it needs no custom k6 binary (a pinned xk6 build would add Go, a compile and an unpinned module to
# every CI run). k6 stays the tool for what it is good at: the HTTP load and the exact count through the API.
#
# Environment (the make target passes them): K6_IMAGE, COMPOSE (the compose command with the env file, as words separated by
# spaces, no quoting inside), ENV_FILE, SHORT, VUS,
# DURATION, FLEET, STAGE_SECONDS, RATES (readings/s per fridge of each ingestion stage), INGEST_RATE, INGEST_SECONDS, DRAIN_S.
# The ingestion needs the compose profile `coldchain` on this machine: Mosquitto is reachable only inside the compose
# network or the cluster, so it cannot be driven from outside against qa (the dashboard scripts can: INGEST=false).
set -euo pipefail

mode=${1:?usage: coldchain.sh ingest|load|stress|spike|clean}
root=$(cd "$(dirname "$0")/.." && pwd)
cd "$root"

ENV_FILE=${ENV_FILE:-deploy/local/.env}
: "${K6_IMAGE:?K6_IMAGE is required (make passes it)}"
# The compose command as an array, so that a path with a space survives. COMPOSE overrides it as words separated by spaces.
if [ -n "${COMPOSE:-}" ]; then
  read -r -a compose <<<"$COMPOSE"
else
  compose=(docker compose --env-file "$ENV_FILE" -f deploy/local/docker-compose.yml)
fi
set -a
# shellcheck disable=SC1090
. "./$ENV_FILE"
set +a
export BASE_URL=${BASE_URL:-${GATEWAY_URL:-http://localhost:${GATEWAY_PORT:-8000}}}
export KEYCLOAK_URL=${KEYCLOAK_URL:-http://localhost:${KEYCLOAK_PORT:-8080}}
export SHORT=${SHORT:-}
INGEST=${INGEST:-true}
results=load-tests/results
mkdir -p "$results"

short() { [[ $SHORT =~ ^(true|1|yes)$ ]]; }
now() { date -u +%Y-%m-%dT%H:%M:%S.%3NZ; }

# One k6 run in the pinned image, host network (the tokens' issuer stays localhost). Credentials as variables, never arguments.
k6() { # <script>
  docker run --rm --network host --user "$(id -u):$(id -g)" -v "$root/load-tests:/scripts" -w /scripts \
    -e BASE_URL -e REALM -e KEYCLOAK_URL -e LOAD_ALLOW_REMOTE_KEYCLOAK -e SHORT -e VUS -e DURATION -e FLEET -e STAGE_SECONDS \
    -e PHASE -e INGEST_STAGES -e INGEST_GATE -e DRAIN_S -e KEYCLOAK_ADMIN_USER -e KEYCLOAK_ADMIN_PASSWORD \
    "$K6_IMAGE" run --quiet "$1"
}

simulator_containers() { # the one-off containers of `compose run coldchain-simulator`
  docker ps -aq --filter "label=com.docker.compose.service=coldchain-simulator" --filter "label=com.docker.compose.oneoff=True"
}

if [ "$mode" = clean ]; then
  rc=0
  k6 coldchain-clean.js || rc=$?
  left=$(simulator_containers)
  if [ -n "$left" ]; then
    echo "Removing simulator container(s) a killed run left: $left"
    # shellcheck disable=SC2086
    docker rm -f $left >/dev/null
  fi
  exit "$rc"
fi

# ---------------------------------------------------------------------------------------------------------------
# The simulator
require_coldchain() {
  if ! "${compose[@]}" --profile coldchain ps --status running --services 2>/dev/null | grep -qx mosquitto; then
    echo "ERROR: the Mosquitto container of the compose profile coldchain is not running (make up PROFILE=\"platform coldchain\")." >&2
    exit 2
  fi
  # Built here only when it is not there yet (CI builds it with the other images: build-stack-images.sh).
  docker image inspect yawar/coldchain-simulator:local >/dev/null 2>&1 ||
    "${compose[@]}" --profile coldchain --profile coldchain-simulator build coldchain-simulator >/dev/null
}

IDS=''
prepare_fleet() { # <fridges>
  PHASE=prepare FLEET=$1 k6 coldchain-ingest.js
  IDS=$(tr -d '\n' <"$results/coldchain-fleet.ids")
  [ -n "$IDS" ] || { echo "ERROR: no fleet ids written" >&2; exit 2; }
}

STAGES_JSON=''
STAGE_NO=0
# One simulator run (a one-off container, removed when it ends): every fridge of the fleet publishes at the given rate for the
# given time; its output, which ends with the count of published readings, goes to the log.
simulate() { # <rate per fridge> <seconds> <log>
  "${compose[@]}" --profile coldchain --profile coldchain-simulator run --rm --no-deps -T \
    -e "SIMULATOR_FRIDGE_IDS=$IDS" -e "SIMULATOR_RATE=$1" -e "SIMULATOR_RUN_SECONDS=$2" -e SIMULATOR_SCENARIO=NORMAL \
    coldchain-simulator >"$3" 2>&1
}
counted() { # <log> -> "published silent failed"
  local line
  # The JVM prints the numbers with a thousands separator ("1,010 published"); it logs the line twice (hook and main).
  line=$(sed -n 's/.*stopped: \([0-9,]*\) published, \([0-9,]*\) silent, \([0-9,]*\) failed.*/\1 \2 \3/p' "$1" | tail -1 | tr -d ',')
  [ -n "$line" ] || { echo "ERROR: the simulator did not report its count, see $1" >&2; exit 2; }
  echo "$line"
}
record_stage() { # <rate> <fridges> <from> <to> <log>
  local counts published silent failed
  counts=$(counted "$5") || exit 2
  read -r published silent failed <<<"$counts"
  STAGE_NO=$((STAGE_NO + 1))
  [ -z "$STAGES_JSON" ] || STAGES_JSON+=','
  STAGES_JSON+=$(printf '{"name":"s%d","rate":%s,"fridges":%s,"from":"%s","to":"%s","published":%s,"silent":%s,"failed":%s}' \
    "$STAGE_NO" "$1" "$2" "$3" "$4" "$published" "$silent" "$failed")
  echo "stage s$STAGE_NO: $2 fridges x $1 readings/s, $published published by the simulator ($silent silent, $failed failed)"
}
verify() { # <fridges>
  printf '[%s]\n' "$STAGES_JSON" >"$results/coldchain-$mode-stages.json"   # what was published and when, for the record
  PHASE=verify FLEET=$1 INGEST_STAGES="[$STAGES_JSON]" k6 coldchain-ingest.js
}

cleanup_simulator() {
  local left
  left=$(simulator_containers)
  # shellcheck disable=SC2086
  [ -z "$left" ] || docker rm -f $left >/dev/null 2>&1 || true
}

if [ "$mode" = ingest ]; then
  if short; then dflt_fridges=10 dflt_rates='2 5' dflt_seconds=20; else dflt_fridges=50 dflt_rates='2 5 10 20' dflt_seconds=60; fi
  fridges=${FLEET:-$dflt_fridges}
  rates=${RATES:-$dflt_rates}
  seconds=${STAGE_SECONDS:-$dflt_seconds}
  require_coldchain
  trap cleanup_simulator EXIT   # whatever ends the script: a failed step, set -e, a signal
  trap 'exit 130' INT TERM
  prepare_fleet "$fridges"
  for rate in $rates; do
    from=$(now)
    simulate "$rate" "$seconds" "$results/coldchain-ingest-simulator-$rate.log"
    to=$(now)
    record_stage "$rate" "$fridges" "$from" "$to" "$results/coldchain-ingest-simulator-$rate.log"
  done
  verify "$fridges"
  exit $?
fi

# ---------------------------------------------------------------------------------------------------------------
# load | stress | spike: the dashboard script, with ingestion in the background unless INGEST=false
case "$mode" in
  load) script=coldchain-load.js ;;
  spike) script=coldchain-spike.js ;;
  stress) script=coldchain-stress.js ;;
  *) echo "usage: coldchain.sh ingest|load|stress|spike|clean" >&2; exit 2 ;;
esac

if [ "$INGEST" != true ]; then
  k6 "$script"
  exit $?
fi

if short; then fridges=${FLEET:-10}; else fridges=${FLEET:-50}; fi
rate=${INGEST_RATE:-2}

# How long the simulator runs: the setup of the script (about 0.5 s per user) plus its own duration, so that both end about
# together. It has to end by itself: its count of published readings is printed only on a normal end (a SIGTERM races with
# the logging shutdown of the JVM and can lose the line), and that count is what the integrity check needs.
to_seconds() { # <duration like 30s, 5m, 1h or empty> <default seconds>
  case $1 in
    *h) echo $((${1%h} * 3600)) ;;
    *m) echo $((${1%m} * 60)) ;;
    *s) echo "${1%s}" ;;
    *) echo "$2" ;;
  esac
}
if short; then d_users=10 d_hold=30 d_ramp=10 d_spike=40 d_spike_s=65 d_stress=30 d_stress_s=70; else d_users=100 d_hold=300 d_ramp=60 d_spike=300 d_spike_s=320 d_stress=400 d_stress_s=$((5 * (30 + ${STAGE_SECONDS:-90}) + 10)); fi
case "$mode" in
  load) users=${VUS:-$d_users}; test_s=$((d_ramp + $(to_seconds "${DURATION:-}" "$d_hold") + 10)) ;;
  spike) users=${VUS:-$d_spike}; test_s=$d_spike_s ;;
  stress) users=${VUS:-$d_stress}; test_s=$d_stress_s ;;
esac
seconds=${INGEST_SECONDS:-$((20 + users / 2 + test_s))}
require_coldchain
trap cleanup_simulator EXIT   # whatever ends the script: a failed step, set -e, a signal
trap 'exit 130' INT TERM
prepare_fleet "$fridges"
log="$results/coldchain-$mode-simulator.log"
from=$(now)
simulate "$rate" "$seconds" "$log" &
simulator_pid=$!
rc=0
k6 "$script" || rc=$?
echo "k6 finished; waiting for the simulator (planned ${seconds} s)"
wait "$simulator_pid" || { echo "ERROR: the simulator run failed, see $log" >&2; rc=1; }
to=$(now)
record_stage "$rate" "$fridges" "$from" "$to" "$log"
verify "$fridges" || rc=$?
exit "$rc"
