#!/usr/bin/env bash
# The directory of a backup, put back into a recreated environment (YAW-359): the staff keep their directory object id,
# their password and their groups, Keycloak keeps their user id, and Keycloak still binds over LDAPS although the new
# environment has another CA. A real Samba AD (the image of deploy/ad, started as the chart starts it), a real Keycloak
# with the realm of the repository and its PostgreSQL run in Docker; nothing leaves the PC.
#
# The copy and the restore are the functions the node scripts use (ad_backup, ad_replace, ad_bind_ensure of
# deploy/aws/node-lib.sh); kubectl is played by Docker: the StatefulSet is the Samba container, its volume claim a Docker
# volume, the tools Pod a second container on that volume.
#
#   1. environment A: the directory is provisioned and seeded; a user gets another password and one more group, so that
#      the directory differs from a fresh seed; the user signs in through Keycloak;
#   2. the directory is copied (Samba AD stopped meanwhile);
#   3. environment A is destroyed (directory volume, its CA, Keycloak; the Keycloak database stays, as after its restore);
#   4. environment B: a new CA and a fresh directory, where the same user has another object id (control); the copy is
#      put back before Keycloak starts; same object id, groups, password, Keycloak user id; LDAPS bind from Keycloak;
#   5. control: in a third environment, without the copy, Keycloak does not keep the user (SKIP_CONTROL=1 leaves it out).
#
# Usage: make ad-backup-test      Env: KEEP=1 keeps the containers for inspection. Needs Docker and python3.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
umask 077
work=$(mktemp -d)
id=$$
export WORK=$work IMAGE=yawar/samba-ad:backup-test NET=yawar-adtest-$id PG=yawar-adtest-pg-$id KC=yawar-adtest-kc-$id \
  SAMBA=yawar-adtest-samba-$id TOOLS=yawar-adtest-tools-$id VOL=yawar-adtest-data-$id TLSVOL=yawar-adtest-tls-$id ROOT=$root
failures=0
cleanup() {
  if [ -z "${KEEP:-}" ]; then
    docker rm -f "$KC" "$SAMBA" "$TOOLS" "$PG" >/dev/null 2>&1 || true
    docker volume rm "$VOL" "$TLSVOL" >/dev/null 2>&1 || true
    docker network rm "$NET" >/dev/null 2>&1 || true
  fi
  rm -rf "$work"
}
trap cleanup EXIT

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
eq() { [ -n "$1" ] && [ "$1" = "$2" ]; }
differ() { [ -n "$1" ] && [ -n "$2" ] && [ "$1" != "$2" ]; }
finish() {
  [ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
  echo "all checks passed"
  exit 0
}

user=yw.recruit01
extra_group=GG-YAW-AUDITOR
compose=$root/deploy/local/compose.yaml
pg_image=$(sed -n 's/^    image: \(postgres:[^ ]*\).*/\1/p' "$compose" | head -n1)
kc_image=$(sed -n 's/^    image: \(quay\.io\/keycloak\/keycloak:[^ ]*\).*/\1/p' "$compose" | head -n1)
cli_image=$(sed -n 's/^    image: \(adorsys\/keycloak-config-cli:[^ ]*\).*/\1/p' "$compose" | head -n1)
[ -n "$pg_image" ] && [ -n "$kc_image" ] && [ -n "$cli_image" ] || { echo "images not found in $compose" >&2; exit 1; }

# --- the Secrets of the environment (samba-ad-secrets and the others), generated here and never printed
mkdir "$work/secret" "$work/bin" "$work/backup"
password() { printf 'Yw%s-7a' "$(openssl rand -hex 8)"; }
AD_ADMIN_PASSWORD=$(password) POSTGRES_PASSWORD=$(openssl rand -hex 12) KEYCLOAK_ADMIN_PASSWORD=$(openssl rand -hex 12)
DONORS_KEYCLOAK_CLIENT_SECRET=$(openssl rand -hex 16)
KC_DB_PASSWORD=$POSTGRES_PASSWORD KC_BOOTSTRAP_ADMIN_PASSWORD=$KEYCLOAK_ADMIN_PASSWORD KEYCLOAK_PASSWORD=$KEYCLOAK_ADMIN_PASSWORD
export AD_ADMIN_PASSWORD POSTGRES_PASSWORD KEYCLOAK_ADMIN_PASSWORD DONORS_KEYCLOAK_CLIENT_SECRET KC_DB_PASSWORD \
  KC_BOOTSTRAP_ADMIN_PASSWORD KEYCLOAK_PASSWORD # passed to the containers by name, never in an argument
{
  printf 'SVC_KEYCLOAK=%s\n' "$(password)"
  while IFS=';' read -r name _; do
    case $name in '' | \#*) continue ;; esac
    key=${name//./_}
    printf '%s=%s\n' "${key^^}" "$(password)"
  done <"$root/deploy/ad/users.csv"
} >"$work/secret/passwords.env"
stored() { sed -n "s/^$1=//p" "$work/secret/passwords.env" | head -n1; } # <key of passwords.env>

# --- kubectl, played by Docker
cat >"$work/bin/directory-up" <<'EOF'
#!/usr/bin/env bash
# The pod samba-ad-0 as the chart starts it (templates/samba-ad.yaml): the seed next to the domain controller, the LDAPS
# certificate from a volume of its own (the Secret samba-ad-tls) mounted over the data volume.
set -euo pipefail
docker run -d --name "$SAMBA" --hostname samba-ad --network "$NET" --network-alias samba-ad \
  -e AD_REALM=YAWAR.LAB -e AD_DOMAIN=YAWAR -e AD_ADMIN_PASSWORD \
  -v "$VOL:/var/lib/samba" -v "$TLSVOL:/var/lib/samba/tls:ro" \
  -v "$ROOT/deploy/ad/seed-users.sh:/opt/yawar/ad/seed-users.sh:ro" -v "$ROOT/deploy/ad/users.csv:/opt/yawar/ad/users.csv:ro" \
  -v "$WORK/secret:/opt/yawar/ad-passwords:ro" --entrypoint bash "$IMAGE" -c '
    rm -f /tmp/seed.done
    (
      mkdir -p /tmp/ad-secrets
      install -m 600 /opt/yawar/ad-passwords/passwords.env /tmp/ad-secrets/passwords.env || exit 1
      until AD_LOCAL=1 AD_SECRETS_DIR=/tmp/ad-secrets bash /opt/yawar/ad/seed-users.sh; do
        echo "yawar: directory seed failed, retrying" >&2; sleep 10
      done
      touch /tmp/seed.done
    ) &
    exec /usr/local/bin/entrypoint.sh' >/dev/null
EOF
cat >"$work/bin/directory-ready" <<'EOF'
#!/usr/bin/env bash
# The readiness probe of the chart: the users exist and LDAPS answers.
for _ in $(seq 1 120); do
  docker exec "$SAMBA" bash -c 'test -f /tmp/seed.done && exec 3<>/dev/tcp/127.0.0.1/636' >/dev/null 2>&1 && exit 0
  sleep 5
done
echo "the directory did not become ready" >&2
docker logs --tail 30 "$SAMBA" >&2 || true
exit 1
EOF
cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = -n ] && shift 2
case "$1 $2" in
  "get statefulset")
    case "$*" in
      *"-o json"*) printf '{"spec":{"template":{"spec":{"containers":[{"name":"samba-ad","image":"%s"}]}}}}\n' "$IMAGE" ;;
      *) echo statefulset.apps/samba-ad ;;
    esac ;;
  "scale statefulset")
    docker stop -t 60 "$SAMBA" >/dev/null 2>&1 || true
    docker rm -f "$SAMBA" >/dev/null 2>&1 || true
    if [ "$4" != --replicas=0 ]; then "$WORK/bin/directory-up"; fi ;;
  "wait --for=delete" | "wait --for=condition=Ready") : ;;
  "rollout status") "$WORK/bin/directory-ready" ;;
  "delete pod") docker rm -f "$TOOLS" >/dev/null 2>&1 || true ;;
  "create -f") docker run -d --name "$TOOLS" -v "$VOL:/var/lib/samba" --entrypoint sleep "$IMAGE" 7200 >/dev/null ;;
  "exec -i")
    case $3 in
      yawar-ad-tools) container=$TOOLS ;;
      postgres-0) container=$PG ;;
      deployment/keycloak) container=$KC ;;
      *) container=$SAMBA ;;
    esac
    while [ "$1" != -- ]; do shift; done
    shift
    exec docker exec -i "$container" "$@" ;;
  "get secret") sed -n 's/^SVC_KEYCLOAK=//p' "$WORK/secret/passwords.env" | head -n1 | tr -d '\n' ;;
  *) echo "unexpected kubectl call: $*" >&2; exit 1 ;;
esac
EOF
chmod 700 "$work/bin/directory-up" "$work/bin/directory-ready" "$work/bin/kubectl"

# --- Keycloak: sign-in with the browser flow of the web app and the LDAP connection test of its admin API
cat >"$work/kc.py" <<'EOF'
import importlib.util, pathlib, sys

root = pathlib.Path(sys.argv[1])
spec = importlib.util.spec_from_file_location("test_federation", root / "deploy/keycloak/test_federation.py")
tf = importlib.util.module_from_spec(spec)
spec.loader.exec_module(tf)
tr = tf.tr
if sys.argv[2] == "sign-in":  # <user>, password on stdin: prints "<Keycloak user id> <staff roles>"
    claims, error = tf.sign_in(sys.argv[3], sys.stdin.read())
    if not claims:
        sys.exit("sign-in refused: " + error)
    print(claims["sub"], ",".join(tf.staff_roles(claims)))
else:  # bind: Keycloak itself binds to the directory with the stored bind credential, over LDAPS with its truststore
    token = tr.admin_token()
    providers = tr.admin("/components?type=org.keycloak.storage.UserStorageProvider", token)[2]
    ad = next(c for c in providers if c["name"] == tf.PROVIDER)
    cfg = {k: (v[0] if v else "") for k, v in ad["config"].items()}
    status, _, body = tr.admin("/testLDAPConnection", token, "POST", {
        "action": "testAuthentication", "componentId": ad["id"], "connectionUrl": cfg["connectionUrl"],
        "bindDn": cfg["bindDn"], "bindCredential": "**********", "useTruststoreSpi": cfg["useTruststoreSpi"],
        "connectionTimeout": cfg.get("connectionTimeout", "5000"), "startTls": cfg.get("startTls", "false"),
        "authType": cfg.get("authType", "simple")})
    if status != 204:
        sys.exit(f"Keycloak cannot bind to the directory: {status} {str(body)[:200]}")
EOF
kc() { KC_URL=http://localhost:$port KC_REALM=yawar-dev KEYCLOAK_ADMIN_USER=admin python3 -I "$work/kc.py" "$root" "$@" 2>"$work/kc.err"; }
sign_in() { kc sign-in "$user"; }       # password on stdin
keycloak_binds() { kc bind </dev/null; }

new_environment() { # a new CA, an empty directory volume, Samba AD provisioned and seeded
  docker volume create "$VOL" >/dev/null
  docker volume create "$TLSVOL" >/dev/null
  # As the chart: a new CA and a certificate for samba-ad, without the key of the CA.
  docker run --rm -v "$TLSVOL:/tls" --entrypoint bash "$IMAGE" -c '
    set -e
    cd /tls
    openssl req -x509 -newkey rsa:2048 -nodes -days 30 -subj "/CN=Yawar Lab AD CA" -keyout ca.key -out ca.pem 2>/dev/null
    openssl req -newkey rsa:2048 -nodes -subj "/CN=samba-ad.yawar.lab" -keyout key.pem -out cert.csr 2>/dev/null
    printf "subjectAltName=DNS:samba-ad,DNS:samba-ad.yawar.lab,DNS:localhost,IP:127.0.0.1\nextendedKeyUsage=serverAuth\n" >san.ext
    openssl x509 -req -in cert.csr -CA ca.pem -CAkey ca.key -CAcreateserial -days 30 -extfile san.ext -out cert.pem 2>/dev/null
    rm -f ca.key ca.srl cert.csr san.ext
    chmod 600 key.pem
    chmod 644 ca.pem cert.pem'
  "$work/bin/directory-up"
  "$work/bin/directory-ready"
}
destroy_environment() {
  docker rm -f "$KC" "$SAMBA" "$TOOLS" >/dev/null 2>&1 || true
  docker volume rm "$VOL" "$TLSVOL" >/dev/null
}
keycloak_up() { # trusts the CA of the environment, as the chart mounts it
  docker run -d --name "$KC" --network "$NET" --network-alias keycloak -p 127.0.0.1::8080 \
    -e KC_DB=postgres -e KC_DB_URL=jdbc:postgresql://postgres:5432/keycloak -e KC_DB_USERNAME=keycloak \
    -e KC_DB_PASSWORD -e KC_BOOTSTRAP_ADMIN_USERNAME=admin \
    -e KC_BOOTSTRAP_ADMIN_PASSWORD -e KC_HEALTH_ENABLED=true -e KC_HTTP_PORT=8080 \
    -e KC_HOSTNAME_STRICT=false -e KC_TRUSTSTORE_PATHS=/opt/keycloak/ad-tls/ca.pem \
    -v "$TLSVOL:/opt/keycloak/ad-tls:ro" "$kc_image" start-dev >/dev/null
  port=$(docker port "$KC" 8080/tcp | head -n1 | sed 's/.*://')
  for _ in $(seq 1 90); do
    python3 -I -c 'import sys, urllib.request; urllib.request.urlopen(sys.argv[1], timeout=3)' \
      "http://localhost:$port/realms/master" >/dev/null 2>&1 && return 0
    sleep 3
  done
  echo "Keycloak did not start" >&2
  docker logs --tail 30 "$KC" >&2 || true
  return 1
}
realm_import() { # the realm of the repository with the AD provider on, as the Job keycloak-config applies it
  KC_AD_BIND_PASSWORD=$(stored SVC_KEYCLOAK) docker run --rm --network "$NET" \
    -e KEYCLOAK_URL=http://keycloak:8080 -e KEYCLOAK_USER=admin -e KEYCLOAK_PASSWORD \
    -e KEYCLOAK_AVAILABILITYCHECK_ENABLED=true -e KEYCLOAK_AVAILABILITYCHECK_TIMEOUT=180s \
    -e IMPORT_FILES_LOCATIONS=/config/yawar-dev.yaml -e IMPORT_VARSUBSTITUTION_ENABLED=true -e IMPORT_CACHE_ENABLED=false \
    -e IMPORT_MANAGED_REQUIRED_ACTION=no-delete -e IMPORT_MANAGED_GROUP=no-delete -e KC_WEB_URL=http://localhost:5173 \
    -e DONORS_KEYCLOAK_CLIENT_SECRET -e KC_SMTP_HOST=mailpit -e KC_SMTP_PORT=1025 -e KC_AD_ENABLED=true \
    -e KC_AD_URL=ldaps://samba-ad:636 -e KC_AD_BIND_DN='CN=svc.keycloak,OU=Servicios,OU=Yawar,DC=yawar,DC=lab' \
    -e KC_AD_BIND_PASSWORD -v "$root/deploy/keycloak/realms:/config:ro" -v "$root/deploy/keycloak/import.sh:/import.sh:ro" \
    --entrypoint sh "$cli_image" /import.sh >"$work/import.log" 2>&1 || { tail -n 20 "$work/import.log" >&2; return 1; }
}
object_id() { docker exec "$SAMBA" samba-tool user show "$user" --attributes=objectGUID | sed -n 's/^objectGUID: //p'; }
groups_of() { docker exec "$SAMBA" samba-tool user getgroups "$user" | LC_ALL=C sort | paste -sd, -; }
ca_of() { docker run --rm -v "$TLSVOL:/tls:ro" --entrypoint openssl "$IMAGE" x509 -in /tls/ca.pem -noout -fingerprint -sha256; }

docker build -q -t "$IMAGE" "$root/deploy/ad" >/dev/null
for image in "$pg_image" "$kc_image" "$cli_image"; do
  "$root/.github/scripts/retry.sh" 5 15 docker pull --quiet "$image" >/dev/null
done
docker network create "$NET" >/dev/null
docker run -d --name "$PG" --network "$NET" --network-alias postgres -e POSTGRES_USER=keycloak -e POSTGRES_PASSWORD \
  -e POSTGRES_DB=keycloak "$pg_image" >/dev/null

export ENVIRONMENT=qa SRC_DIR=$root KUBECONFIG=$work/no-cluster PATH=$work/bin:$PATH
# shellcheck source=deploy/aws/node-lib.sh
. "$root/deploy/aws/node-lib.sh"

# --- 1. environment A
echo "environment A: directory, Keycloak and the realm"
new_environment
keycloak_up
realm_import
changed=$(password) # the user changed the password after the seed, and joined one more group
printf '%s\n%s\n' "$changed" "$changed" | docker exec -i "$SAMBA" samba-tool user setpassword "$user" >/dev/null 2>&1
docker exec "$SAMBA" samba-tool group addmembers "$extra_group" "$user" >/dev/null
before=$(printf '%s' "$changed" | sign_in || true)
check "a staff user signs in through Keycloak" test -n "$before"
check "Keycloak binds to the directory over LDAPS" keycloak_binds
id_a=$(object_id)
groups_a=$(groups_of)
# What the restore compares when a backup has no directory: the ids Keycloak stores and the ids of the directory.
docker exec "$PG" pg_dump -U keycloak -Fc keycloak >"$work/keycloak.dump"
stores_id() { kc_dump_staff_ids <"$work/keycloak.dump" | grep -qix "$id_a"; }
lists_id() { ad_live_ids | grep -qix "$id_a"; }
check "Keycloak stores the object id of the directory for the user (LDAP_ID)" stores_id
check "... which the running directory lists" lists_id
ca_a=$(ca_of)

# --- 2. the copy
check "the directory is copied, with Samba AD stopped meanwhile" ad_backup "$work/backup/directory"
[ "$failures" -eq 0 ] || finish # nothing to restore
directory_answers() { docker exec "$SAMBA" samba-tool domain info 127.0.0.1 >/dev/null 2>&1; }
check "... and Samba AD runs again" directory_answers
check "... the copy holds the database of the directory" bash -c 'tar -tf "$1" ./private/sam.ldb >/dev/null' _ "$work/backup/directory/samba.tar"
check "... the number of its accounts and their ids, as a digest" grep -Eq '^[0-9]+ [0-9a-f]{64}$' "$work/backup/directory/accounts"
check "... and not the LDAPS certificate (it belongs to the environment)" bash -c '! tar -tf "$1" | grep -q "^\./tls/."' _ "$work/backup/directory/samba.tar"

# --- 3 and 4. the environment is destroyed and created again
echo "environment B: a new CA and a fresh directory"
destroy_environment
new_environment
check "control: in a directory created fresh the user has another object id" differ "$(object_id)" "$id_a"
check "the new environment has another CA" differ "$(ca_of)" "$ca_a"
check "the directory of the backup is put back" ad_replace "$work/backup/directory"
check "... and the bind account of Keycloak accepts the password of this environment" ad_bind_ensure
keycloak_up # after the directory, as the restore starts it
realm_import
after=$(printf '%s' "$changed" | sign_in || true)
check "the staff user has the same directory object id" eq "$(object_id)" "$id_a"
check "... the same group memberships" eq "$(groups_of)" "$groups_a"
check "... signs in through Keycloak with the same password" test -n "$after"
check "... as the same Keycloak user (same id)" eq "${after%% *}" "${before%% *}"
check "... with the same roles" eq "${after#* }" "${before#* }"
# (The password of the seed proves nothing here: Samba AD accepts the previous password of an account for 60 minutes,
# "old password allowed period". The changed password, the extra group and the object id are what only the copy has.)
check "Keycloak binds to the restored directory over LDAPS, trusting the CA of the new environment" keycloak_binds

# A cluster whose Secret holds another bind password than the directory of the backup: the account is set to it.
other=$(password)
sed -i "s/^SVC_KEYCLOAK=.*/SVC_KEYCLOAK=$other/" "$work/secret/passwords.env"
bind_is_reset() { ad_bind_ensure | grep -q "set to the one of this cluster"; }
bind_works() { secret samba-ad-secrets SVC_KEYCLOAK | ad_bind; }
check "a bind account with the password of the backup is set to the one of this environment" bind_is_reset
check "... which then binds" bind_works

# --- 5. control: without the copy Keycloak does not keep the user. It still holds the account with the id of the old
# directory, which clashes with the account of the new one: listing users fails, so the realm cannot be applied; where
# it can, the user is imported again under another id.
if [ -z "${SKIP_CONTROL:-}" ]; then
  echo "environment C: a fresh directory and no copy"
  destroy_environment
  new_environment
  keycloak_up
  not_kept() {
    local fresh
    realm_import 2>/dev/null || return 0
    fresh=$(stored YW_RECRUIT01 | tr -d '\n' | sign_in) || return 0
    differ "${fresh%% *}" "${before%% *}"
  }
  check "control: without the directory of the backup Keycloak does not keep the user" not_kept
  # RESET_STAFF_ACCOUNTS=1: the users imported from the old directory are removed, the realm is applied and the staff
  # sign in again, as new Keycloak users.
  not_listed() { ! ad_live_ids | grep -qix "$id_a"; }
  check "... whose id the fresh directory does not list" not_listed
  check "the users imported from the old directory can be removed from Keycloak" kc_remove_imported_users yawar-dev
  check "... the realm is applied then" realm_import
  again=$(stored YW_RECRUIT01 | tr -d '\n' | sign_in || true)
  check "... and the staff user signs in again, as a new Keycloak user" differ "${again%% *}" "${before%% *}"
fi
finish
