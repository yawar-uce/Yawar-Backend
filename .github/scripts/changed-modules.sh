#!/usr/bin/env bash
# Monorepo (YAW-224): which modules a change touches, so CI and the deployment work only on them.
#
#   Shared inputs (root pom.xml, .mvn/, mvnw, yawar-platform/) touch every Java module.
#   <module>/ touches that module (every top-level folder with a pom.xml).
#   deploy/ad/ touches the samba-ad image.
#   Anything else (docs, Helm, Terraform, workflows) touches no module: nothing is rebuilt.
#
# Usage: changed-modules.sh --maven  <base> [head]   comma list for "mvnw -pl" ("" = none, "ALL" = full build)
#        changed-modules.sh --images <base> [head]   one image module per line (the names of build-images.sh --list)
#        changed-modules.sh --stack  <base> [head]   "true" when the e2e/load stack must be started again
#        changed-modules.sh --coldchain <base> [head] "true" when the cold-chain job (e2e + k6) must run: ms-cold-chain, the
#                                                     simulator, the gateway, what --stack treats as shared (root pom.xml,
#                                                     mvnw, .mvn/, yawar-platform/), Makefile and build.mk, the local stack,
#                                                     n8n, the Grafana files, Keycloak, the e2e and load tests, the CI scripts
#                                                     and ci.yml
#        changed-modules.sh --tls-restore <base> [head] "true" when the kind test of the restored TLS certificate
#                                                     (make kind-tls-test, YAW-358) must run: deploy/aws/, deploy/helm/,
#                                                     deploy/kind/, the backup and restore scripts and their test, the
#                                                     retry helper and the file that pins the cert-manager version
#        changed-modules.sh --brokers <base> [head]   "true" when the drain test against real brokers (make quiesce-test,
#                                                     YAW-363) must run: node-quiesce.sh, its test, node-lib.sh, the
#                                                     compose file (the broker images) and the retry helper
#        changed-modules.sh --directory-restore <base> [head] "true" when the test of the restored directory (make
#                                                     ad-backup-test, YAW-359) must run: deploy/ad/, deploy/aws/,
#                                                     deploy/keycloak/, the compose file (its image versions), the chart
#                                                     templates of Samba AD and Keycloak, and the retry helper
# An empty, all-zero or unknown <base> (first push, force push, new branch) means "everything changed".
set -euo pipefail

mode=${1:?usage: $0 --maven|--images|--stack|--coldchain|--tls-restore|--directory-restore|--brokers <base> [head]}
base=${2:-}
head=${3:-HEAD}
cd "$(git rev-parse --show-toplevel)"

mapfile -t java_modules < <(for p in */pom.xml; do dirname "$p"; done)
shared='^(pom\.xml|mvnw|mvnw\.cmd|\.mvn/|yawar-platform/)'

all=false
if [ -z "$base" ] || [[ $base =~ ^0+$ ]] || ! git cat-file -e "$base^{commit}" 2>/dev/null; then
  all=true
  files=""
else
  files=$(git diff --name-only "$base" "$head")
fi
touched() { [ "$all" = true ] || grep -qE "$1" <<<"$files"; }

case $mode in
  --maven)
    if [ "$all" = true ] || grep -qE '^(pom\.xml|mvnw|mvnw\.cmd|\.mvn/)' <<<"$files"; then echo ALL; exit 0; fi
    # Only the modules of the root reactor can go to "mvnw -pl": a folder with a pom.xml of its own that the root pom
    # lists only under a profile (e2e-tests) is built by its own job, and naming it here fails the whole build
    # ("Could not find the selected project in the reactor").
    mapfile -t reactor < <(sed '/<profiles>/,$d' pom.xml | sed -n 's:.*<module>\(.*\)</module>.*:\1:p')
    changed=()
    for m in "${java_modules[@]}"; do
      if printf '%s\n' "${reactor[@]}" | grep -qx "$m" && touched "^$m/"; then changed+=("$m"); fi
    done
    # CI runs "mvnw -pl <list> -am -amd": -amd adds the modules that depend on the list, but -am adds the dependencies
    # of the named modules only. A dependent with other dependencies (saga-e2e-tests needs ms-inventory and
    # ms-distribution) is named here, so that -am builds all of them. Repeated until nothing new depends on the list.
    if [ ${#changed[@]} -gt 0 ]; then
      grew=true
      while [ "$grew" = true ]; do
        grew=false
        for m in "${reactor[@]}"; do
          if printf '%s\n' "${changed[@]}" | grep -qx "$m" || [ ! -f "$m/pom.xml" ]; then continue; fi
          for c in "${changed[@]}"; do
            if grep -q "<artifactId>$c</artifactId>" "$m/pom.xml"; then changed+=("$m"); grew=true; break; fi
          done
        done
      done
      # keep the order of the reactor
      ordered=()
      for m in "${reactor[@]}"; do
        if printf '%s\n' "${changed[@]}" | grep -qx "$m"; then ordered+=("$m"); fi
      done
      changed=("${ordered[@]}")
    fi
    (IFS=,; echo "${changed[*]}")
    ;;
  --images)
    script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)
    while read -r m; do
      [ -n "$m" ] || continue
      # if/then, never "touched && echo": when the last module did not change, "&&" would leave the loop (and the
      # script) with status 1 and callers such as resolve-image-tags.sh would read it as "nothing changed".
      if [ "$m" = samba-ad ]; then
        if touched '^deploy/ad/'; then echo "$m"; fi
      elif touched "$shared" || touched "^$m/"; then
        echo "$m"
      fi
    done < <("$script_dir/build-images.sh" --list)
    ;;
  --stack)
    if touched "$shared|^(deploy/local/|deploy/keycloak/|deploy/n8n/|e2e-tests/|load-tests/|Makefile|build\.mk|\.github/workflows/ci\.yml|\.github/scripts/(e2e-|build-stack))" ||
      touched "^($(IFS='|'; echo "${java_modules[*]}"))/"; then echo true; else echo false; fi
    ;;
  --coldchain)
    # Narrower than --stack: the job starts the cold-chain profile with the platform and runs only the ColdChain*E2E classes
    # and the cold-chain k6 scripts, so a change to ms-donors or ms-appointments alone does not need it.
    # What --stack treats as shared (the root pom, the wrapper, yawar-platform) and its Makefile and build.mk apply here too.
    if touched "$shared|^(ms-cold-chain/|coldchain-simulator/|api-gateway/|deploy/local/|deploy/n8n/|deploy/grafana/|deploy/keycloak/|e2e-tests/|load-tests/|Makefile|build\.mk|\.github/scripts/|\.github/workflows/ci\.yml)"; then
      echo true
    else
      echo false
    fi
    ;;
  --tls-restore)
    # The test starts a kind cluster with cert-manager: only worth its minutes when the code it exercises changed.
    if touched '^(deploy/aws/|deploy/helm/|deploy/kind/|\.github/scripts/(db-(backup|restore|common)|test-db-backup|retry)\.sh$|infra/terraform/modules/yawar-k8s/main\.tf$)'; then
      echo true
    else
      echo false
    fi
    ;;
  --directory-restore)
    # The test starts a real Samba AD three times and a real Keycloak: minutes, only spent when what it exercises changed.
    if touched '^(deploy/ad/|deploy/aws/|deploy/keycloak/|deploy/local/compose\.yaml$|deploy/helm/yawar/templates/(samba-ad|keycloak)\.yaml$|\.github/scripts/retry\.sh$)'; then
      echo true
    else
      echo false
    fi
    ;;
  --brokers)
    if touched '^(deploy/aws/(node-quiesce|quiesce-brokers-test|node-lib)\.sh$|deploy/local/compose\.yaml$|\.github/scripts/retry\.sh$)'; then
      echo true
    else
      echo false
    fi
    ;;
  *) echo "usage: $0 --maven|--images|--stack|--coldchain|--tls-restore|--directory-restore|--brokers <base> [head]" >&2; exit 2 ;;
esac
exit 0 # the answer is the output: a status other than 0 means an error, never "nothing changed"
