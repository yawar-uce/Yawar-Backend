#!/usr/bin/env bash
# Checks that a custom domain resolves to exactly the public IPs of the environment (YAW-230) before Helm installs
# the Ingress with it; otherwise Let's Encrypt (HTTP-01) cannot reach the cluster and HTTPS fails.
# Retries for up to 5 minutes (DNS propagation), then fails with the records to create.
#
# Usage: check-domain.sh <host> "<ip> [ip ...]"
set -euo pipefail

host=${1:?usage: $0 <host> "<ip> [ip ...]"}
read -ra want <<<"${2:?public IPs}"
mapfile -t expected < <(printf '%s\n' "${want[@]}" | sort -u)

for attempt in $(seq 1 10); do
  mapfile -t got < <(getent ahostsv4 "$host" 2>/dev/null | awk '{print $1}' | sort -u || true)
  missing=()
  for ip in "${expected[@]}"; do
    printf '%s\n' "${got[@]}" | grep -qx "$ip" || missing+=("$ip")
  done
  extra=()
  for ip in "${got[@]}"; do
    [ -n "$ip" ] || continue
    printf '%s\n' "${expected[@]}" | grep -qx "$ip" || extra+=("$ip")
  done
  if [ ${#missing[@]} -eq 0 ] && [ ${#extra[@]} -eq 0 ] && [ ${#got[@]} -gt 0 ]; then
    echo "$host resolves to ${got[*]}: OK"
    echo "| Domain | \`$host\` → ${got[*]} (DNS OK) |" >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
    exit 0
  fi
  echo "attempt $attempt/10: $host resolves to '${got[*]:-nothing}', expected '${expected[*]}'"
  sleep 30
done

{
  echo "### The domain $host does not point to this environment yet"
  echo
  echo "Ask for these DNS records (type A, TTL 300 or less), wait until they resolve and run the deployment again:"
  echo
  echo "| Name | Type | Value |"
  echo "|---|---|---|"
  for ip in "${expected[@]}"; do echo "| \`$host\` | A | \`$ip\` |"; done
  if [ ${#extra[@]} -gt 0 ]; then echo; echo "Remove these other A records: ${extra[*]}"; fi
  echo
  echo "Until then, empty the variable PUBLIC_HOST of this environment to keep using sslip.io."
} >>"${GITHUB_STEP_SUMMARY:-/dev/null}"
echo "::error::$host must resolve to: ${expected[*]} (now: ${got[*]:-nothing}). See the job summary for the DNS records."
exit 1
