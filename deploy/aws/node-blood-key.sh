#!/usr/bin/env bash
# Runs on the control-plane node (SSM): puts the blood type key of the cluster into an SSM SecureString, for the
# one-time copy to GitHub (make blood-key-export), which deletes the parameter right after reading it. Never printed.
#
# Env: ENVIRONMENT (qa|production), OUTPUT_PARAMETER, SRC_DIR
set -euo pipefail
: "${ENVIRONMENT:?}" "${OUTPUT_PARAMETER:?}"
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
file=$(mktemp)
trap 'rm -f "$file"' EXIT

key=$(kubectl -n "$NS" get secret ms-donors-secrets --ignore-not-found \
  -o 'go-template={{with index .data "DONORS_BLOOD_TYPE_KEY"}}{{. | base64decode}}{{end}}')
if [ -z "$key" ]; then
  echo "NO_KEY: this cluster has no blood type key yet (use make blood-key-new)" >&2
  exit 3
fi
KEY=$key python3 -I -c 'import json, os, sys
print(json.dumps({"Name": sys.argv[1], "Type": "SecureString", "Overwrite": True, "Value": os.environ["KEY"]}))' \
  "$OUTPUT_PARAMETER" >"$file"
aws ssm put-parameter --cli-input-json "file://$file" >/dev/null
echo "key stored in $OUTPUT_PARAMETER"
