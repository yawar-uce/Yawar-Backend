#!/usr/bin/env bash
# Monorepo deployment (YAW-224): decides the image tag of every backend service for this commit, so only what changed
# is rebuilt and restarted. For each module of build-images.sh --list:
#   1. yawar/<module>:<TAG> is already in ECR (re-run): use it;
#   2. the newest image in ECR was built from a commit whose files of this module are the same as TAG's
#      (changed-modules.sh between the two commits does not list it): reuse that tag, nothing is built and Helm does
#      not restart the service;
#   3. otherwise (module changed, no image yet, unknown commit): TAG, to be built by push-images.sh.
# Writes "<module>\t<tag>" lines to <out-file> and prints the modules to build (one per line).
#
# Usage (repository root, full history): TAG=<sha> AWS_REGION=<region> resolve-image-tags.sh <out-file>
set -euo pipefail

out=${1:?usage: $0 <out-file>}
TAG=${TAG:?TAG (the commit SHA) is required}
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

summary() { echo "$1" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"; }
summary "### Image of every service (monorepo, YAW-224)"
summary ""
summary "| Service | Tag | Why |"
summary "|---|---|---|"

: >"$out"
while read -r module; do
  [ -n "$module" ] || continue
  repository="yawar/$module"
  if aws ecr describe-images --repository-name "$repository" --image-ids "imageTag=$TAG" >/dev/null 2>&1; then
    tag=$TAG why="already in ECR"
  else
    newest=$(aws ecr describe-images --repository-name "$repository" --filter tagStatus=TAGGED \
      --query 'sort_by(imageDetails,&imagePushedAt)[-1].imageTags[0]' --output text 2>/dev/null || true)
    tag=$TAG why="changed (or no earlier image): built now"
    if [[ $newest =~ ^[0-9a-f]{40}$ ]] && git cat-file -e "$newest^{commit}" 2>/dev/null; then
      # The output is saved first: a failure of changed-modules.sh stops the script instead of reading as "unchanged"
      # (in "! changed-modules.sh | grep -qx", with pipefail, its status 1 made every module look unchanged).
      changed=$("$script_dir/changed-modules.sh" --images "$newest" "$TAG")
      if ! grep -qx "$module" <<<"$changed"; then
        tag=$newest why="unchanged since ${newest:0:7}: reused, not restarted"
      fi
    fi
    if [ "$tag" = "$TAG" ]; then
      echo "$module"
    fi
  fi
  printf '%s\t%s\n' "$module" "$tag" >>"$out"
  summary "| \`$repository\` | \`${tag:0:12}\` | $why |"
done < <("$script_dir/build-images.sh" --list)
