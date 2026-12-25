#!/usr/bin/env bash
# The platform part of the promotion to production (YAW-29) deploys only the platform services. Renders the chart with the values
# of production and the Helm arguments that deploy.yml adds for it, and checks that config-server,
# discovery-service and api-gateway run while ms-donors and the web do not (0 replicas). Without those arguments the
# same chart runs them, so the check fails if the arguments stop working.
#
# Also what only qa runs (YAW-370): ms-inventory and ms-distribution are deployed together with the qa values, on the node
# they share, with their database Jobs and their images; production does not render them.
#
# And what no environment runs yet (YAW-383, YAW-392): ms-traceability and ms-notifications are not rendered with the qa nor the production values, and
# enabling one renders the service with its database Job.
#
# And the trace sampling of production (YAW-341): 0.2 in every service, also in the ones that are still off there, because
# yawar-config no longer sets it and the default of a service is 1.0.
set -euo pipefail
cd "$(dirname "$0")/../.."

chart=deploy/helm/yawar
read -ra part6 <<<"$(.github/scripts/release-parts.sh platform-helm-args)"
failures=0

# charts/ is not committed (.gitignore): the sub-chart is packed here, as node-deploy.sh does before installing.
helm dependency build "$chart" >/dev/null 2>&1 || { echo "FAIL helm dependency build $chart"; helm dependency build "$chart" 2>&1 | grep -v 'walk.go' | tail -5; exit 1; }

# "<deployment> <replicas>" of every Deployment of the chart.
replicas() { # <extra helm arguments...>
  local rendered
  rendered=$(mktemp)
  helm template yawar "$chart" -n yawar-production -f "$chart/values-prod.yaml" \
    --set global.publicUrl=https://yawar.example --set global.image.registry=registry.example \
    --set-string global.image.tag=aaaa --set-string web.image.tag=bbbb "$@" >"$rendered" 2>"$rendered.err" ||
    { grep -v 'walk.go' "$rendered.err" >&2; rm -f "$rendered" "$rendered.err"; return 1; }
  awk '
      function flush() { if (kind == "Deployment") print name, (replicas == "" ? 1 : replicas); kind = name = replicas = "" }
      /^---/ { flush(); next }
      /^kind: / { kind = $2 }
      kind == "Deployment" && name == "" && /^  name: / { name = $2 }
      kind == "Deployment" && /^  replicas: / { replicas = $2 }
      END { flush() }' "$rendered"
  rm -f "$rendered" "$rendered.err"
}
check() { # <name> <deployments> <service> <running|stopped>
  local count
  count=$(awk -v s="$3" '$1 == s {print $2}' <<<"$2")
  [ -n "$count" ] || count=0 # a Deployment that is not rendered does not run either
  case $4 in
    running) [ "$count" -gt 0 ] || { echo "FAIL $1: $3 has $count replicas"; failures=$((failures + 1)); return 0; } ;;
    stopped) [ "$count" -eq 0 ] || { echo "FAIL $1: $3 has $count replicas"; failures=$((failures + 1)); return 0; } ;;
  esac
  echo "PASS $1: $3 $4"
}

without=$(replicas)
[ -n "$without" ] || { echo "FAIL the chart does not render with the production values"; exit 1; }
for s in config-server discovery-service api-gateway ms-donors ms-appointments ms-cold-chain web; do check "full chart" "$without" "$s" running; done

with=$(replicas "${part6[@]}")
for s in config-server discovery-service api-gateway; do check "platform part" "$with" "$s" running; done
for s in ms-donors ms-appointments ms-cold-chain web; do check "platform part" "$with" "$s" stopped; done

# --- qa only (YAW-370): ms-inventory and ms-distribution, together, on the node they share (supply-chain) ---
for s in ms-inventory ms-distribution; do check "production" "$without" "$s" stopped; done

qa=$(mktemp)
helm template yawar "$chart" -n yawar-qa -f "$chart/values-qa.yaml" \
  --set global.publicUrl=https://yawar.example --set global.image.registry=registry.example \
  --set-string global.image.tag=aaaa --set-string web.image.tag=bbbb >"$qa" 2>"$qa.err" ||
  { echo "FAIL the chart does not render with the qa values"; grep -v 'walk.go' "$qa.err"; rm -f "$qa" "$qa.err"; exit 1; }
manifest() { # <kind> <name>: that object of the qa render, every line without its indentation
  awk -v kind="$1" -v name="$2" '
      function flush() { if (k == kind && n == name) printf "%s", doc; doc = k = n = "" }
      /^---/ { flush(); next }
      { line = $0; sub(/^[ -]+/, "", line); doc = doc line "\n" }
      /^kind: / { k = $2 }
      n == "" && /^  name: / { n = $2 }
      END { flush() }' "$qa"
}
expect() { # <name> <text> <line>: the line is in the text
  if grep -qxF -- "$3" <<<"$2"; then echo "PASS $1"; else echo "FAIL $1: no line '$3'"; failures=$((failures + 1)); fi
}
for s in ms-inventory ms-distribution; do
  deployment=$(manifest Deployment "$s")
  expect "qa: $s is deployed" "$deployment" "kind: Deployment"
  expect "qa: $s selects the supply-chain node" "$deployment" "yawar.io/service: supply-chain"
  expect "qa: $s tolerates the taint of the node (key)" "$deployment" "key: yawar.io/service"
  expect "qa: $s tolerates the taint of the node (value)" "$deployment" "value: supply-chain"
  expect "qa: $s tolerates the taint of the node (effect)" "$deployment" "effect: NoSchedule"
  expect "qa: $s requests 50m of CPU" "$deployment" "cpu: 50m"
  # The image of a service that qa turns on is built, scanned and published by the qa deployment.
  expect "qa: the image of $s is built and published" "$(.github/scripts/build-images.sh --list)" "$s"
done
# Their databases and owner roles are created by a Job each, on the in-cluster PostgreSQL.
for job in inventory-db-1 distribution-db-1; do
  expect "qa: the Job $job creates the database" "$(manifest Job "$job")" "kind: Job"
done
# --- not deployed yet (YAW-383): nothing of them with the values of qa and production; on, with a database Job ---
prod=$(mktemp)
render_with() { # <file> <values file> <extra arguments...>
  local out=$1 values=$2; shift 2
  helm template yawar "$chart" -n yawar-test -f "$chart/$values" --set global.publicUrl=https://yawar.example \
    --set global.image.registry=registry.example --set-string global.image.tag=aaaa \
    --set-string web.image.tag=bbbb "$@" >"$out" 2>"$out.err" ||
    { echo "FAIL the chart does not render with $values $*"; grep -v 'walk.go' "$out.err"; exit 1; }
}
render_with "$prod" values-prod.yaml
for name in traceability notifications; do
  s="ms-$name"
  for file in "$qa" "$prod"; do
    if grep -Eq -- "name: \"?(ms-)?$name(-|\"|$)" "$file"; then
      echo "FAIL $s is rendered with the values of $([ "$file" = "$qa" ] && echo qa || echo production)"
      failures=$((failures + 1))
    else
      echo "PASS $s is not rendered with the values of $([ "$file" = "$qa" ] && echo qa || echo production)"
    fi
  done
  if .github/scripts/build-images.sh --list | grep -qx "$s"; then
    echo "FAIL the image of $s is published although nothing runs it"; failures=$((failures + 1))
  else
    echo "PASS the image of $s is not published"
  fi
  render_with "$qa.on" values-qa.yaml --set "$s.enabled=true"
  cp "$qa" "$qa.off"; cp "$qa.on" "$qa"    # manifest() reads $qa
  expect "enabled: $s is deployed" "$(manifest Deployment "$s")" "kind: Deployment"
  expect "enabled: $s reads its Secret" "$(manifest Deployment "$s")" "name: $s-secrets"
  expect "enabled: the Job of ${name}_db" "$(manifest Job "$name-db-1")" "kind: Job"
  expect "enabled: the Job creates ${name}_db" "$(manifest Job "$name-db-1")" \
    "{ name: ${name^^}_DB_NAME, value: \"${name}_db\" }"
  if [ "$name" = notifications ]; then
    expect "enabled: the links of $s are of the environment" "$(manifest Deployment "$s")" 'value: "https://yawar.example"'
    if manifest Deployment "$s" | grep -qE "BOT_TOKEN|CONTACT_KEY|SMTP_PASSWORD"; then
      echo "FAIL the secrets of $s are in its Deployment"; failures=$((failures + 1))
    else
      echo "PASS the secrets of $s are only in its Secret"
    fi
  fi
  cp "$qa.off" "$qa"
done

# --- production samples 20 % of the traces (YAW-341), also in the services that it does not run yet ---
off=(ms-inventory ms-distribution ms-traceability ms-notifications)
for s in "${off[@]}"; do check "production" "$without" "$s" stopped; done
render_with "$prod" values-prod.yaml --set "$(IFS=,; echo "${off[*]/%/.enabled=true}")"
cp "$prod" "$qa"                           # manifest() reads $qa
for s in api-gateway ms-donors ms-appointments ms-cold-chain "${off[@]}"; do
  sampling=$(manifest Deployment "$s" | awk '/^name: TRACING_SAMPLING$/ { getline; print }')
  if [ "$sampling" = 'value: "0.2"' ]; then echo "PASS production: $s samples 0.2 of the traces"
  else echo "FAIL production: $s has TRACING_SAMPLING '${sampling:-not set}', not 0.2"; failures=$((failures + 1)); fi
done
rm -f "$prod" "$prod.err" "$qa.on" "$qa.on.err" "$qa.off"
rm -f "$qa" "$qa.err"

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "The platform part deploys only the platform services."
