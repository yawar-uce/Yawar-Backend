#!/usr/bin/env bash
# Builds the Docker image of every module that has a Dockerfile (plus samba-ad, in deploy/ad) and scans it with
# Trivy (V-03).
# A HIGH or CRITICAL vulnerability with a fix available fails the script.
#
# Build context: the repository root when the Dockerfile copies yawar-platform or its own folder by name (COPY/ADD, any
# flags, e.g. ms-donors, coldchain-simulator), otherwise the module folder (e.g. config-server). Images are tagged yawar/<module>:<tag> (TAG, default: local); pushing to
# ECR is done by the CD workflow (YAW-16), not here.
#
# Usage: TAG=<sha> .github/scripts/build-images.sh [module ...]    (no arguments = every module)
#        .github/scripts/build-images.sh --list                      (prints the modules, builds nothing)
# Env:   TRIVY_IMAGE (default aquasec/trivy:0.70.0, pinned by digest), TRIVY_CACHE_DIR (default ~/.cache/trivy)
#        BUILD_CACHE_DIR   layer cache of build-stack-images.sh: a module with a folder there is built from it (read only)
set -euo pipefail

TAG=${TAG:-local}
# Same Trivy as the filesystem scan of ci.yml (trivy-action v0.36.0 → 0.70.0), pinned by digest.
TRIVY_IMAGE=${TRIVY_IMAGE:-aquasec/trivy:0.70.0@sha256:be1190afcb28352bfddc4ddeb71470835d16462af68d310f9f4bca710961a41e}
TRIVY_CACHE_DIR=${TRIVY_CACHE_DIR:-$HOME/.cache/trivy}
mkdir -p "$TRIVY_CACHE_DIR"

# Images whose Dockerfile is not in a top-level module folder: image name -> folder.
declare -A elsewhere=([samba-ad]=deploy/ad)

list=false
if [ "${1:-}" = --list ]; then
  list=true
  shift
fi
if [ $# -gt 0 ]; then
  modules=("$@")
else
  # A service switched off in the Helm chart (a top-level key of values.yaml with "enabled: false", e.g.
  # ms-appointments while it is under construction) has no image and no ECR repository yet: it is not listed, so
  # it is neither built, scanned nor published until the flag is removed (YAW-237).
  disabled=()
  values=deploy/helm/yawar/values.yaml
  if [ -f "$values" ]; then
    mapfile -t disabled < <(awk '/^[A-Za-z0-9_-]+:/ { key = $1; sub(/:$/, "", key); next }
      /^  enabled:[ ]*false([ ]|$)/ && key != "" { print key }' "$values")
  fi
  # qa turns a service on before values.yaml does (production keeps it off): its image is needed all the same, and the
  # same digest is what production will receive.
  qa_values=deploy/helm/yawar/values-qa.yaml
  if [ -f "$qa_values" ] && [ ${#disabled[@]} -gt 0 ]; then
    mapfile -t in_qa < <(awk '/^[A-Za-z0-9_-]+:/ { key = $1; sub(/:$/, "", key); next }
      /^  enabled:[ ]*true([ ]|$)/ && key != "" { print key }' "$qa_values")
    still=()
    for d in "${disabled[@]}"; do
      case " ${in_qa[*]} " in *" $d "*) ;; *) still+=("$d") ;; esac
    done
    disabled=("${still[@]}")
  fi
  mapfile -t found < <(
    for f in */Dockerfile; do if [ -f "$f" ]; then dirname "$f"; fi; done
    for m in "${!elsewhere[@]}"; do if [ -f "${elsewhere[$m]}/Dockerfile" ]; then echo "$m"; fi; done
  )
  modules=()
  for m in "${found[@]}"; do
    skip=false
    for d in "${disabled[@]}"; do if [ "$m" = "$d" ]; then skip=true; fi; done
    if ! $skip; then modules+=("$m"); fi
  done
fi
if $list; then
  if [ ${#modules[@]} -gt 0 ]; then printf '%s\n' "${modules[@]}"; fi
  exit 0
fi
if [ ${#modules[@]} -eq 0 ]; then
  echo "No module has a Dockerfile yet: nothing to build."
  exit 0
fi

# The layer with the Alpine security fixes is rebuilt once a day even when the rest comes from the cache (YAW-232).
today=$(date -u +%Y-%m-%d)

failed=()
for module in "${modules[@]}"; do
  dir=${elsewhere[$module]:-$module}
  dockerfile="$dir/Dockerfile"
  [ -f "$dockerfile" ] || { echo "::error::$dockerfile not found"; exit 2; }
  # The simulator does not use yawar-platform but copies "coldchain-simulator/pom.xml": its context is the root too.
  if grep -qE "^(COPY|ADD)( --[^ ]+)* (\./)?(yawar-platform|$module)/" "$dockerfile"; then context=.; else context=$dir; fi
  image="yawar/$module:$TAG"

  echo "::group::build $image (context: $context)"
  if [ -n "${BUILD_CACHE_DIR:-}" ] && [ -d "$BUILD_CACHE_DIR/$module" ]; then
    docker buildx inspect yawar-cache >/dev/null 2>&1 || docker buildx create --name yawar-cache --driver docker-container >/dev/null
    docker buildx build --builder yawar-cache --progress plain --pull --load --build-arg "SECURITY_UPDATES_DATE=$today" \
      --cache-from "type=local,src=$BUILD_CACHE_DIR/$module" -f "$dockerfile" -t "$image" "$context"
  else
    docker build --pull --build-arg "SECURITY_UPDATES_DATE=$today" -f "$dockerfile" -t "$image" "$context"
  fi
  echo "::endgroup::"

  # YAW-226: the application inside the image is complete and its libraries are not corrupt.
  "$(dirname "$0")/verify-image.sh" "$image"

  echo "::group::trivy $image"
  # Exit code 3 = vulnerabilities found; any other non-zero code is a scan error (network, disk), not a finding.
  rc=0
  docker run --rm -v /var/run/docker.sock:/var/run/docker.sock -v "$TRIVY_CACHE_DIR:/root/.cache/trivy" \
    "$TRIVY_IMAGE" image --quiet --scanners vuln --severity HIGH,CRITICAL --ignore-unfixed --exit-code 3 "$image" \
    || rc=$?
  if [ "$rc" -eq 3 ]; then
    failed+=("$image")
  elif [ "$rc" -ne 0 ]; then
    echo "::error::Trivy could not scan $image (exit code $rc)"
    exit "$rc"
  fi
  echo "::endgroup::"
done

if [ ${#failed[@]} -gt 0 ]; then
  echo "::error::HIGH/CRITICAL vulnerabilities with a fix in: ${failed[*]}"
  exit 1
fi
echo "Built and scanned: ${modules[*]} (tag $TAG), no HIGH/CRITICAL findings."
