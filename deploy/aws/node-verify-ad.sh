#!/usr/bin/env bash
# Runs on the control-plane node (qa): the Active Directory federation checks of deploy/keycloak/test_federation.py
# against the deployed realm, with the passwords of the cluster Secrets.
#
# Env: ENVIRONMENT (qa only), PUBLIC_URL, SRC_DIR
set -euo pipefail
: "${ENVIRONMENT:?}" "${PUBLIC_URL:?}"
[ "$ENVIRONMENT" = qa ] || { echo "these checks change test accounts: qa only" >&2; exit 2; }
SRC_DIR=${SRC_DIR:-/opt/yawar/src}
# shellcheck source=deploy/aws/node-lib.sh
. "$SRC_DIR/deploy/aws/node-lib.sh"
umask 077
passwords=$(mktemp)
trap 'rm -f "$passwords"' EXIT
secret samba-ad-secrets passwords.env >"$passwords"
KC_URL=$PUBLIC_URL/auth KC_REALM=$NS KC_WEB_URL=$PUBLIC_URL \
KEYCLOAK_ADMIN_USER=$(secret keycloak-secrets KC_BOOTSTRAP_ADMIN_USERNAME) \
KEYCLOAK_ADMIN_PASSWORD=$(secret keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD) \
DONORS_KEYCLOAK_CLIENT_SECRET=$(secret ms-donors-secrets DONORS_KEYCLOAK_CLIENT_SECRET) \
AD_PASSWORDS_FILE=$passwords AD_SAMBA_CMD="kubectl -n $NS exec samba-ad-0 -- samba-tool" \
  python3 -I "$SRC_DIR/deploy/keycloak/test_federation.py" check
