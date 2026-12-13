#!/usr/bin/env bash
# Builds the service images of the compose profile `platform` (yawar/<service>:local) with a layer cache on disk, which
# CI keeps between runs: Maven and the dependencies are then not downloaded again. With service names as arguments it builds
# those instead (the cold-chain job: ms-cold-chain and coldchain-simulator on top of what the gateway needs).
#
# Usage (from the repository root): .github/scripts/build-stack-images.sh [service ...]     Env: CACHE_DIR, BUILDER
set -euo pipefail

CACHE_DIR=${CACHE_DIR:-$HOME/.cache/yawar-buildx}
BUILDER=${BUILDER:-yawar-cache}
docker buildx inspect "$BUILDER" >/dev/null 2>&1 || docker buildx create --name "$BUILDER" --driver docker-container >/dev/null

logs=$(mktemp -d)
trap 'rm -rf "$logs"' EXIT

build() { # <service>
  local service=$1 context=$1
  # ms-donors, ms-appointments and ms-cold-chain copy yawar-platform, and coldchain-simulator copies its own folder by
  # name, so their build context is the repository root (same rule as build-images.sh).
  if grep -qE "^(COPY|ADD)( --[^ ]+)* (\./)?(yawar-platform|$service)/" "$service/Dockerfile"; then context=.; fi
  docker buildx build --builder "$BUILDER" --progress plain --load -f "$service/Dockerfile" -t "yawar/$service:local" \
    --build-arg "SECURITY_UPDATES_DATE=$(date -u +%Y-%m-%d)" \
    --cache-from "type=local,src=$CACHE_DIR/$service" \
    --cache-to "type=local,dest=$CACHE_DIR/$service.new,mode=max" "$context"
}

# In parallel, as "docker compose build" does; each log is printed on its own afterwards.
services=(config-server discovery-service ms-donors ms-appointments api-gateway)
if [ $# -gt 0 ]; then services=("$@"); fi
pids=()
for service in "${services[@]}"; do
  build "$service" >"$logs/$service.log" 2>&1 &
  pids+=($!)
done
failed=()
for i in "${!services[@]}"; do
  service=${services[$i]}
  ok=true
  wait "${pids[$i]}" || ok=false
  echo "::group::build yawar/$service:local"
  cat "$logs/$service.log"
  echo "::endgroup::"
  if $ok; then
    # Replace the old cache so that it does not grow with every run.
    rm -rf "${CACHE_DIR:?}/$service"
    mv "$CACHE_DIR/$service.new" "$CACHE_DIR/$service"
  else
    failed+=("$service")
  fi
done
if [ ${#failed[@]} -gt 0 ]; then
  echo "::error::Could not build: ${failed[*]}"
  exit 1
fi
