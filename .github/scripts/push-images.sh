#!/usr/bin/env bash
# Publishes every image of build-images.sh --list (the modules with a Dockerfile and samba-ad) to Amazon ECR as
# yawar/<module>:<commit SHA> (YAW-16).
# For each module:
#   1. the tag already exists (ECR tags are immutable): nothing to do, so the job can be re-run;
#   2. otherwise it is built and scanned by build-images.sh and then pushed: a finding blocks the push (V-03).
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
  list=$("$script_dir/build-images.sh" --list)
  modules=()
  if [ -n "$list" ]; then mapfile -t modules <<<"$list"; fi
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

summary() { echo "$1" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"; }
summary "### Images in Amazon ECR (tag \`$TAG\`)"
summary ""
summary "| Repository | Result |"
summary "|---|---|"

for module in "${modules[@]}"; do
  repository="yawar/$module"
  if image_exists "$repository" "$TAG"; then
    result="already published"
  else
    TAG="$TAG" "$script_dir/build-images.sh" "$module"
    docker tag "$repository:$TAG" "$registry/$repository:$TAG"
    docker push "$registry/$repository:$TAG"
    # YAW-226: what ECR stored is exactly what was built (same manifest digest).
    local_digest=$(docker image inspect --format '{{range .RepoDigests}}{{println .}}{{end}}' "$registry/$repository:$TAG" \
      | sed -n "s#^$registry/$repository@##p" | head -1)
    remote_digest=$(aws ecr describe-images --repository-name "$repository" --image-ids "imageTag=$TAG" \
      --query 'imageDetails[0].imageDigest' --output text)
    if [ -z "$local_digest" ]; then
      echo "::warning::$repository:$TAG: docker did not report the pushed digest; ECR has $remote_digest"
    elif [ "$local_digest" != "$remote_digest" ]; then
      echo "::error::$repository:$TAG: the digest in ECR ($remote_digest) is not the pushed one ($local_digest)"
      exit 1
    fi
    result="built, scanned, pushed and digest checked (\`${remote_digest:7:12}\`)"
  fi
  echo "$repository:$TAG: $result"
  summary "| \`$repository\` | $result |"
done
