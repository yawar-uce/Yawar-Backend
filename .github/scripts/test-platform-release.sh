#!/usr/bin/env bash
# The platform part of the promotion to production (YAW-29) deploys only the platform services. Renders the chart with the values
# of production and the Helm arguments that deploy.yml adds for it, and checks that config-server,
# discovery-service and api-gateway run while ms-donors and the web do not (0 replicas). Without those arguments the
# same chart runs them, so the check fails if the arguments stop working.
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

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "The platform part deploys only the platform services."
