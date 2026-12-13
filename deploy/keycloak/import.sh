#!/bin/sh
# Applies the realm with keycloak-config-cli, limits what the ms-donors service account may do and then empties the user
# cache (YAW-41), so that no account cached before a change of roles or of the AD mappers is served afterwards (Keycloak
# is not restarted by an import). Any failure fails the import.
# Runs inside the keycloak-config-cli image: compose service keycloak-config and the Helm Job of the same name.
# Env: KEYCLOAK_URL, KEYCLOAK_USER, KEYCLOAK_PASSWORD, IMPORT_FILES_LOCATIONS (/…/<realm>.yaml).
set -eu

realm=${IMPORT_FILES_LOCATIONS##*/}
realm=${realm%.yaml}
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT

fail() {
  echo "import: $*" >&2
  exit 1
}

# The administrator of the import; password and token go through stdin, not the command line.
login() {
  token=$(printf '%s' "$KEYCLOAK_PASSWORD" |
    curl -fsS -m 30 --data grant_type=password --data client_id=admin-cli \
      --data-urlencode "username=$KEYCLOAK_USER" --data-urlencode password@- \
      "$KEYCLOAK_URL/realms/master/protocol/openid-connect/token" |
    sed -n 's/.*"access_token":"\([^"]*\)".*/\1/p')
  [ -n "$token" ] || fail "no administrator token"
  token_at=$(date +%s)
}

# That token lasts a minute: renewed before it gets old, also in the middle of the loops.
renew() { [ $(($(date +%s) - token_at)) -lt 30 ] || login; }

# Long time limit: listing AD accounts while AD is slow takes Keycloak seconds for each of them.
admin() { # <method> <path under the realm> [JSON body]
  renew
  method=$1 path=$2
  shift 2
  [ $# -eq 0 ] || set -- -H 'Content-Type: application/json' --data "$1"
  printf 'Authorization: Bearer %s' "$token" |
    curl -fsS -m 120 -X "$method" -H @- -H 'Accept: application/json' "$@" "$KEYCLOAK_URL/admin/realms/$realm$path"
}

# Id of the only element of a JSON list; "id" comes first in the representations Keycloak lists here.
first_id() { sed -n 's/^\[{"id":"\([^"]*\)".*/\1/p'; }

client_id() { # <clientId>
  found=$(admin GET "/clients?clientId=$1")
  id=$(printf '%s' "$found" | first_id)
  [ -n "$id" ] || fail "realm $realm has no client $1"
  printf '%s' "$id"
}

# Creates the policy or permission, or puts it back as written here: looked up by name, so it is never duplicated.
# permission=false: /policy lists the permissions too, and the name filter matches substrings.
find_authz() { # <policy|permission> <name>
  admin GET "$authz/$1?permission=$([ "$1" = permission ] && echo true || echo false)&name=$2&max=2"
}
upsert() { # <policy|permission> <type> <name> <JSON body>
  found=$(find_authz "$1" "$3")
  id=$(printf '%s' "$found" | first_id)
  if [ -n "$id" ]; then
    admin PUT "$authz/$1/$2/$id" "{\"id\":\"$id\",$4}" >/dev/null
  else
    [ "$found" = "[]" ] || fail "unexpected answer looking up $3"
    admin POST "$authz/$1/$2" "{$4}" >/dev/null
  fi
}

# On all users ms-donors only reads: `manage` there would also allow the realm-wide operations (create users, end every
# session, unlink every AD account).
view_all_users() {
  upsert permission scope ms-donors-users \
    '"name":"ms-donors-users","resourceType":"Users","scopes":["view"],"policies":["ms-donors-client"]'
}

# First of all, before anything below can fail: a realm that already granted more loses it now, so that a run that stops
# half way never leaves it. Keycloak may still be starting.
tries=0
until curl -fs -m 5 -o /dev/null "$KEYCLOAK_URL/realms/master"; do
  tries=$((tries + 1))
  [ "$tries" -lt 120 ] || fail "Keycloak does not answer"
  sleep 5
done
login
status=$(printf 'Authorization: Bearer %s' "$token" |
  curl -sS -m 30 -o /dev/null -w '%{http_code}' -H @- "$KEYCLOAK_URL/admin/realms/$realm")
case $status in
  200)
    # Not in one pipeline: a failed request would read as "no such client" and skip this.
    found=$(admin GET "/clients?clientId=admin-permissions")
    permissions=$(printf '%s' "$found" | first_id)
    [ -n "$permissions" ] || [ "$found" = "[]" ] || fail "unexpected answer looking up admin-permissions"
    if [ -n "$permissions" ]; then
      authz="/clients/$permissions/authz/resource-server"
      found=$(find_authz permission ms-donors-users)
      [ "$found" = "[]" ] || view_all_users
    fi
    ;;
  404) ;; # a realm this import is about to create
  *) fail "looking for realm $realm answered $status" ;;
esac

# shellcheck disable=SC2086 # JAVA_OPTS holds several options
java -Dpolyglot.engine.userResourceCache=/tmp/graalvm ${JAVA_OPTS:-} -jar /app/keycloak-config-cli.jar
login

group_id() { # <group name>
  found=$(admin GET "/group-by-path/$1")
  id=$(printf '%s' "$found" | sed -n 's/^{"id":"\([^"]*\)".*/\1/p')
  [ -n "$id" ] || fail "realm $realm has no group $1"
  printf '%s' "$id"
}

# Permission of ms-donors on the members of a group.
members_permission() { # <name> <policy> <group id>
  upsert permission scope "$1" "\"name\":\"$1\",\"resourceType\":\"Groups\",\"resources\":[\"$3\"],\
\"scopes\":[\"manage-members\"],\"policies\":[\"$2\"]"
}

# Workflow that puts the account of the event into a group. It must have no condition: Keycloak evaluates one while it
# imports an AD account and stores that account disabled.
join_workflow() { # <name> <trigger> <group name>
  body="\"name\":\"$1\",\"enabled\":true,\"on\":\"$2\",\"steps\":[{\"uses\":\"join-group\",\"with\":{\"group\":\"$3\"}}]"
  found=$(admin GET "/workflows?search=$1&exact=true")
  id=$(printf '%s' "$found" | first_id)
  if [ -n "$id" ]; then
    admin PUT "/workflows/$id" "{\"id\":\"$id\",$body}" >/dev/null
  else
    [ "$found" = "[]" ] || fail "unexpected answer looking up the workflow $1"
    admin POST /workflows "{$body}" >/dev/null
  fi
}

# Every user of a paged list into $work/users, one a line, each starting with its "id". Pages overlap, so that accounts
# deleted between two of them push nobody past unseen.
list() { # <path>
  : >"$work/users"
  : >"$work/seen"
  first=0
  while :; do
    renew
    page=$(admin GET "$1?first=$first&max=200&briefRepresentation=true")
    printf '%s\n' "$page" | sed 's/{"id":"/\n&/g' | grep '^{"id":"' >"$work/page" || true
    ids <"$work/page" >"$work/page-ids"
    grep -qvxF -f "$work/seen" "$work/page-ids" || break
    cat "$work/page-ids" >>"$work/seen"
    cat "$work/page" >>"$work/users"
    [ "$(wc -l <"$work/page")" -ge 100 ] || break # nothing can follow
    first=$((first + 100))
  done
}
ids() { cut -d'"' -f4; }
# Of such lines: the service accounts (a person always has an email), and the people who are not directory accounts.
service_accounts() { sed -n '/"username":"service-account-/{/"email":/!p;}'; }
people() { grep -v '"federationLink":' | sed '/"username":"service-account-/{/"email":/!d;}'; }

# Puts a user into a group, or takes it out. One deleted meanwhile (404) is not a failure.
membership() { # <PUT|DELETE> <user id> <group id>
  renew
  status=$(printf 'Authorization: Bearer %s' "$token" |
    curl -sS -m 30 -o /dev/null -w '%{http_code}' -X "$1" -H @- "$KEYCLOAK_URL/admin/realms/$realm/users/$2/groups/$3")
  case $status in
    204 | 404) ;;
    *) fail "changing a group membership answered $status" ;;
  esac
}

# YAW-41: what the ms-donors service account may do. It reads any user, and manages (deletes) only members of the group
# yawar-donors that are not members of yawar-protected: the negative permission wins. keycloak-config-cli cannot declare
# any of this, hence these calls.
service=$(client_id ms-donors)
authz="/clients/$(client_id admin-permissions)/authz/resource-server"
upsert policy client ms-donors-client "\"name\":\"ms-donors-client\",\"logic\":\"POSITIVE\",\"clients\":[\"$service\"]"
view_all_users
donors=$(group_id yawar-donors)
protected=$(group_id yawar-protected)
upsert policy client ms-donors-never "\"name\":\"ms-donors-never\",\"logic\":\"NEGATIVE\",\"clients\":[\"$service\"]"
members_permission ms-donors-protected ms-donors-never "$protected"

# Privileged accounts: holders of a staff role, of a GG-YAW-* role (each carries one) or of a realm-management role.
# AD accounts are members of yawar-protected through the realm's LDAP mapper; other accounts join it when such a role is
# granted to them (workflow) and, for earlier grants and failed workflows, here.
roles=$(admin GET /roles)
mapped=$(printf '%s' "$roles" | grep -o '"name":"GG-YAW-[^"]*"' | cut -d'"' -f4)
[ -n "$mapped" ] || fail "realm $realm has no GG-YAW-* role"
management_client=$(client_id realm-management)
roles=$(admin GET "/clients/$management_client/roles")
management=$(printf '%s' "$roles" | grep -o '"name":"[^"]*"' | cut -d'"' -f4)
[ -n "$management" ] || fail "no realm-management role"
trigger=
paths=
for role in administrator auditor recruitment logistics hospital agent $mapped; do
  trigger="$trigger${trigger:+ or }user-role-granted($role)"
  paths="$paths /roles/$role"
done
for role in $management; do
  trigger="$trigger or user-role-granted(realm-management/$role)"
  paths="$paths /clients/$management_client/roles/$role"
done
join_workflow yawar-protect-staff "$trigger" yawar-protected
for path in $paths; do
  # The workflow does not see a role a user inherits from a group: not allowed.
  groups=$(admin GET "$path/groups")
  [ "$groups" = "[]" ] || fail "a group of realm $realm holds the role ${path##*/}; give it to the users themselves"
  list "$path/users"
  ids <"$work/users" | sort -u >"$work/holders"
  while read -r id; do
    membership PUT "$id" "$protected"
  done <"$work/holders"
done
echo "privileged accounts of realm $realm protected from ms-donors"

# Donors. Accounts created in Keycloak (sign-up, Google, administrator) join yawar-donors by a workflow; AD accounts are
# only imported, which is not that event, so they are never members, not even while AD cannot be reached and its mapper
# does not apply. Every import also adds whoever is missing (accounts that predate the workflow, or that it failed on),
# until a pass finds nobody. A run cut short (the Job has a deadline) continues where it stopped.
members_permission ms-donors-donors ms-donors-client "$donors"
join_workflow yawar-join-donors user-created yawar-donors
pass=0
while :; do
  # Holders first: whoever signs up between the two listings is then a member too, not "missing".
  list "/roles/default-roles-$realm/users"
  people <"$work/users" | ids | sort -u >"$work/people"
  list "/groups/$donors/members"
  ids <"$work/users" | sort -u >"$work/members"
  service_accounts <"$work/users" | ids | sort -u >"$work/services"
  while read -r id; do
    membership DELETE "$id" "$donors"
  done <"$work/services"
  grep -vxF -f "$work/members" "$work/people" >"$work/missing" || true
  [ -s "$work/missing" ] || break
  pass=$((pass + 1))
  [ "$pass" -le 5 ] || fail "accounts still missing from yawar-donors after 5 passes"
  echo "adding $(wc -l <"$work/missing") accounts to yawar-donors"
  while read -r id; do
    membership PUT "$id" "$donors"
  done <"$work/missing"
done
echo "permissions of ms-donors on the users of realm $realm applied"

admin POST /clear-user-cache
echo "user cache of realm $realm cleared"
