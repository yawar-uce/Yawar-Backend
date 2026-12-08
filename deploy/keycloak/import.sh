#!/bin/sh
# Applies the realm with keycloak-config-cli, grants the ms-donors service account its permission on users and then
# empties the user cache (YAW-41), so that no account cached before a change of roles or of the AD mappers is served
# afterwards (Keycloak is not restarted by an import).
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
[ -n "$token" ] || { echo "import: no administrator token" >&2; exit 1; }

admin() { # <method> <path under the realm> [JSON body]
  method=$1 path=$2
  shift 2
  [ $# -eq 0 ] || set -- -H 'Content-Type: application/json' --data "$1"
  printf 'Authorization: Bearer %s' "$token" |
    curl -fsS -m 30 -X "$method" -H @- "$@" "$KEYCLOAK_URL/admin/realms/$realm$path"
}

# Id of the only element of a JSON list; "id" comes first in the representations Keycloak lists here.
first_id() { sed -n 's/^\[{"id":"\([^"]*\)".*/\1/p'; }

client_id() { # <clientId>
  id=$(admin GET "/clients?clientId=$1" | first_id)
  [ -n "$id" ] || { echo "import: realm $realm has no client $1" >&2; exit 1; }
  printf '%s' "$id"
}

# Creates the policy or permission, or puts it back as written here: looked up by name, so it is never duplicated.
# permission=false: /policy lists the permissions too, and the name filter matches substrings.
upsert() { # <policy|permission> <type> <name> <JSON body>
  found=$(admin GET "$authz/$1?permission=$([ "$1" = permission ] && echo true || echo false)&name=$3&max=2")
  id=$(printf '%s' "$found" | first_id)
  if [ -n "$id" ]; then
    admin PUT "$authz/$1/$2/$id" "{\"id\":\"$id\",$4}" >/dev/null
  else
    [ "$found" = "[]" ] || { echo "import: unexpected answer looking up $3" >&2; exit 1; }
    admin POST "$authz/$1/$2" "{$4}" >/dev/null
  fi
}

# YAW-41: the ms-donors service account may view and manage (delete) users, and nothing else: no role mapping, no
# group membership, no realm settings. keycloak-config-cli cannot declare it, hence these Admin API calls.
service=$(client_id ms-donors)
authz="/clients/$(client_id admin-permissions)/authz/resource-server"
upsert policy client ms-donors-client \
  "\"name\":\"ms-donors-client\",\"logic\":\"POSITIVE\",\"clients\":[\"$service\"]"
upsert permission scope ms-donors-users \
  '"name":"ms-donors-users","resourceType":"Users","scopes":["view","manage"],"policies":["ms-donors-client"]'
echo "permission of ms-donors on the users of realm $realm applied"

admin POST /clear-user-cache
echo "user cache of realm $realm cleared"
