#!/usr/bin/env bash
# Read-only checks of a deployed environment through its public URL, with certificate verification: web, runtime
# configuration, Keycloak issuer and the API Gateway. Waits for the certificate and the services first.
#
# Usage: smoke.sh <qa|production> <public-url>      Env: TIMEOUT_S (900), POLL_S (15)
set -euo pipefail

env=${1:?usage: $0 <qa|production> <public-url>}
url=${2:?public url}
realm=yawar-$env
discovery=$url/auth/realms/$realm/.well-known/openid-configuration

deadline=$((SECONDS + ${TIMEOUT_S:-900}))
until curl -fsS -m 10 -o /dev/null "$discovery" 2>/dev/null; do
  [ "$SECONDS" -lt "$deadline" ] || { echo "::error::$discovery does not answer (certificate or Keycloak)."; curl -sS -m 10 -o /dev/null "$discovery" || true; exit 1; }
  sleep "${POLL_S:-15}"
done

failed=0
check() { # <name> <expected> <actual>
  if [ "$2" = "$3" ]; then echo "PASS  $1"; else echo "FAIL  $1 (expected $2, got $3)"; failed=1; fi
}
status() { curl -s -m 20 -o /dev/null -w '%{http_code}' "$1"; }
check "web /" 200 "$(status "$url/")"
check "web /callback" 200 "$(status "$url/callback")"
check "runtime configuration names $realm" 1 "$(curl -s -m 20 "$url/config.js" | grep -c "\"realm\": \"$realm\"")"
check "token issuer" "$url/auth/realms/$realm" "$(curl -s -m 20 "$discovery" | python3 -I -c 'import json,sys;print(json.load(sys.stdin)["issuer"])')"
# The gateway answers 401 without a token once it is up.
check "API without token" 401 "$(status "$url/api/v1/donors/me")"
check "n8n /n8n/" 200 "$(status "$url/n8n/healthz/readiness")"
check "n8n without login" 401 "$(status "$url/n8n/rest/workflows")"
check "Grafana /grafana/" 200 "$(status "$url/grafana/api/health")"
check "Grafana without login" 401 "$(status "$url/grafana/api/datasources")"
exit "$failed"
