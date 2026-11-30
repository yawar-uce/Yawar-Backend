#!/usr/bin/env bash
# Installs the pinned Terraform (checksum verified) and adds it to the PATH of the following workflow steps.
set -euo pipefail

version=1.17.2
sha256=e6f16b2f0b137ee5729caa8c4e79a3bae4ee261acd198a1fcfa8584a6296605b
dir=${RUNNER_TEMP:?}/terraform

curl -sSfLo "$RUNNER_TEMP/terraform.zip" "https://releases.hashicorp.com/terraform/$version/terraform_${version}_linux_amd64.zip"
echo "$sha256  $RUNNER_TEMP/terraform.zip" | sha256sum -c -
unzip -oq "$RUNNER_TEMP/terraform.zip" terraform -d "$dir"
rm "$RUNNER_TEMP/terraform.zip"
echo "$dir" >>"${GITHUB_PATH:?}"
