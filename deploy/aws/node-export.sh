#!/usr/bin/env bash
# Runs on the control-plane node: puts the Keycloak administrator into an SSM SecureString for the tests that CI runs
# against qa. CI deletes the parameter right after reading it.
#
# Env: ENVIRONMENT (qa only), OUTPUT_PARAMETER, AWS_REGION, SRC_DIR
set -euo pipefail
: "${ENVIRONMENT:?}" "${OUTPUT_PARAMETER:?}"
[ "$ENVIRONMENT" = qa ] || { echo "credentials are only exported in qa" >&2; exit 2; }
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
file=$(mktemp)
trap 'rm -f "$file"' EXIT
KEYCLOAK_ADMIN_USER=$(secret keycloak-secrets KC_BOOTSTRAP_ADMIN_USERNAME) \
KEYCLOAK_ADMIN_PASSWORD=$(secret keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD) \
  python3 -I -c 'import json, os, sys
value = json.dumps({k: os.environ[k] for k in ("KEYCLOAK_ADMIN_USER", "KEYCLOAK_ADMIN_PASSWORD")})
print(json.dumps({"Name": sys.argv[1], "Type": "SecureString", "Overwrite": True, "Value": value}))' "$OUTPUT_PARAMETER" >"$file"
aws ssm put-parameter --cli-input-json "file://$file" >/dev/null
echo "credentials stored in $OUTPUT_PARAMETER"
