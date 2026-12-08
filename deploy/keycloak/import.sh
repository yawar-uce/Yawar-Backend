#!/bin/sh
# Applies the realm with keycloak-config-cli and then empties its user cache (YAW-41), so that no account cached before
# a change of roles or of the AD mappers is served afterwards (Keycloak is not restarted by an import).
# Runs inside the keycloak-config-cli image: compose service keycloak-config and the Helm Job of the same name.
# Env: KEYCLOAK_URL, KEYCLOAK_USER, KEYCLOAK_PASSWORD, IMPORT_FILES_LOCATIONS (/…/<realm>.yaml).
set -eu

# shellcheck disable=SC2086 # JAVA_OPTS holds several options
java -Dpolyglot.engine.userResourceCache=/tmp/graalvm ${JAVA_OPTS:-} -jar /app/keycloak-config-cli.jar

realm=${IMPORT_FILES_LOCATIONS##*/}
realm=${realm%.yaml}
# The administrator of the import; password and token go through stdin, not the command line.
token=$(printf '%s' "$KEYCLOAK_PASSWORD" |
  curl -fsS -m 30 --data grant_type=password --data client_id=admin-cli \
    --data-urlencode "username=$KEYCLOAK_USER" --data-urlencode password@- \
    "$KEYCLOAK_URL/realms/master/protocol/openid-connect/token" |
  sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p')
[ -n "$token" ] || { echo "clear-user-cache: no administrator token" >&2; exit 1; }
printf 'Authorization: Bearer %s' "$token" |
  curl -fsS -m 30 -X POST -H @- "$KEYCLOAK_URL/admin/realms/$realm/clear-user-cache"
echo "user cache of realm $realm cleared"
