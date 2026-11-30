#!/usr/bin/env bash
# Publishes the image of every module with a Dockerfile to Amazon ECR as yawar/<module>:<commit SHA> (YAW-16).
# For each module:
#   1. the tag already exists (ECR tags are immutable): nothing to do, so the job can be re-run;
#   2. HEAD is a merge commit with the same files as the merged head (promotion dev -> qa) and that commit has an
#      image: the image gets the new tag too (same digest, no rebuild);
#   3. otherwise it is built and scanned by build-images.sh and then pushed: a finding blocks the push (V-03).
# The ECR repositories are not created here: they belong to Terraform (YAW-24).
#
# Usage (from the repository root): TAG=<sha> AWS_REGION=<region> .github/scripts/push-images.sh [module ...]
# Credentials: the standard AWS_* variables.
set -euo pipefail

TAG=${TAG:?TAG (the commit SHA) is required}
AWS_REGION=${AWS_REGION:?AWS_REGION is required}
export AWS_REGION
script_dir=$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)

if [ $# -gt 0 ]; then
  modules=("$@")
else
  mapfile -t modules < <(for f in */Dockerfile; do [ -f "$f" ] && dirname "$f"; done)
fi
if [ ${#modules[@]} -eq 0 ]; then
  echo "No module has a Dockerfile yet: nothing to publish."
  exit 0
fi

if ! account=$(aws sts get-caller-identity --query Account --output text); then
  echo "::error::The AWS lab credentials are invalid or expired. Start the lab, run 'make aws-secrets' and re-run this job."
  exit 1
fi
registry="$account.dkr.ecr.$AWS_REGION.amazonaws.com"
aws ecr get-login-password | docker login --username AWS --password-stdin "$registry"

# Commit whose images can be reused, empty when HEAD must be built.
source_sha=""
if git rev-parse -q --verify 'HEAD^2' >/dev/null &&
  [ "$(git rev-parse 'HEAD^{tree}')" = "$(git rev-parse 'HEAD^2^{tree}')" ]; then
  source_sha=$(git rev-parse 'HEAD^2')
fi

# Returns 0 when the image exists and 1 when it does not; any other answer of ECR stops the script.
image_exists() { # <repository> <tag>
  local out
  out=$(aws ecr describe-images --repository-name "$1" --image-ids "imageTag=$2" 2>&1) && return 0
  case $out in
    *ImageNotFoundException*) return 1 ;;
    *RepositoryNotFoundException*)
      echo "::error::ECR repository $1 does not exist in $AWS_REGION. Create it with Terraform (YAW-24)." ;;
    *) echo "::error::Could not query ECR repository $1: $out" ;;
  esac
  exit 1
}

# Value of a field of the image tagged <tag>.
image_field() { # <repository> <tag> <JMESPath under images[0]>
  aws ecr batch-get-image --repository-name "$1" --image-ids "imageTag=$2" \
    --accepted-media-types application/vnd.docker.distribution.manifest.v2+json \
    application/vnd.docker.distribution.manifest.list.v2+json application/vnd.oci.image.manifest.v1+json \
    application/vnd.oci.image.index.v1+json \
    --query "images[0].$3" --output text
}

summary() { echo "$1" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"; }
summary "### Images in Amazon ECR (tag \`$TAG\`)"
summary ""
summary "| Repository | Result |"
summary "|---|---|"

for module in "${modules[@]}"; do
  repository="yawar/$module"
  if image_exists "$repository" "$TAG"; then
    result="already published"
  elif [ -n "$source_sha" ] && image_exists "$repository" "$source_sha"; then
    # --image-digest makes ECR reject the manifest if it is not byte for byte the source one.
    manifest=$(image_field "$repository" "$source_sha" imageManifest)
    media_type=$(image_field "$repository" "$source_sha" imageManifestMediaType)
    digest=$(image_field "$repository" "$source_sha" imageId.imageDigest)
    aws ecr put-image --repository-name "$repository" --image-tag "$TAG" --image-manifest "$manifest" \
      --image-manifest-media-type "$media_type" --image-digest "$digest" >/dev/null
    result="same image as \`$source_sha\`"
  else
    TAG="$TAG" "$script_dir/build-images.sh" "$module"
    docker tag "$repository:$TAG" "$registry/$repository:$TAG"
    docker push "$registry/$repository:$TAG"
    result="built, scanned and pushed"
  fi
  echo "$repository:$TAG: $result"
  summary "| \`$repository\` | $result |"
done
