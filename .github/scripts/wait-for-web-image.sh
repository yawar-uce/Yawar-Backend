#!/usr/bin/env bash
# The web image is published by Yawar-Frontend as yawar/web:<its commit SHA>. Prints the SHA of its qa branch once that
# image is in this account's ECR.
#
# Env: GH_TOKEN, AWS_REGION, TIMEOUT_S (900), POLL_S (30)
set -euo pipefail

sha=$(gh api repos/yawar-uce/Yawar-Frontend/commits/qa --jq .sha)
deadline=$((SECONDS + ${TIMEOUT_S:-900}))
until aws ecr describe-images --repository-name yawar/web --image-ids "imageTag=$sha" >/dev/null 2>&1; do
  if [ "$SECONDS" -ge "$deadline" ]; then
    echo "::error::yawar/web:$sha is not in ECR. Re-run the 'publish' job of Yawar-Frontend for its qa branch, then re-run this deployment." >&2
    exit 1
  fi
  echo "waiting for yawar/web:$sha" >&2
  sleep "${POLL_S:-30}"
done
echo "$sha"
