#!/usr/bin/env bash
# Checks the n8n owner login (YAW-218) before it is deployed, with the password rules of n8n 2.49: 8 to 64 characters,
# at least one number and one uppercase letter. The values are never printed.
#
# Env: N8N_OWNER_EMAIL, N8N_OWNER_PASSWORD
set -euo pipefail
export LC_ALL=C.UTF-8 # length in characters, as n8n counts it

email=${N8N_OWNER_EMAIL:-}
password=${N8N_OWNER_PASSWORD:-}
problems=()
[[ $email =~ ^[^@[:space:]]+@[^@[:space:]]+\.[^@[:space:]]+$ ]] || problems+=("N8N_OWNER_EMAIL is not an email address")
if [ "${#password}" -lt 8 ] || [ "${#password}" -gt 64 ]; then
  problems+=("N8N_OWNER_PASSWORD must be 8 to 64 characters long")
fi
[[ $password == *[0123456789]* ]] || problems+=("N8N_OWNER_PASSWORD must contain at least 1 number")
[[ $password == *[ABCDEFGHIJKLMNOPQRSTUVWXYZ]* ]] || problems+=("N8N_OWNER_PASSWORD must contain at least 1 uppercase letter")
[[ $password != *[$'\r\n']* ]] || problems+=("N8N_OWNER_PASSWORD must not contain line breaks")

for problem in "${problems[@]}"; do
  if [ -n "${GITHUB_ACTIONS:-}" ]; then echo "::error::$problem."; else echo "$problem." >&2; fi
done
[ ${#problems[@]} -eq 0 ]
