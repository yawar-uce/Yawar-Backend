#!/usr/bin/env bash
# Runs on the control-plane node (SSM, root): REPLACES the databases of the environment with the ones of a backup of
# make db-backup (YAW-245). The services that write to them are stopped meanwhile. No data is printed.
# A wrong passphrase or a damaged file stop it before anything is touched; if it fails later, the services stay
# stopped and running it again is safe.
#
# Env: ENVIRONMENT (qa|production), BUCKET, OBJECT, PASSPHRASE_PARAMETER, SRC_DIR,
#      DB_MODE (in-cluster | rds, default in-cluster). With rds the databases and their owner roles must already exist
#      (the Job rds-bootstrap of the chart) and the restore runs in a Pod inside the cluster against the RDS endpoint.
set -euo pipefail
export PATH=$PATH:/snap/bin
: "${ENVIRONMENT:?}" "${BUCKET:?}" "${OBJECT:?}" "${PASSPHRASE_PARAMETER:?}"
# shellcheck source=deploy/aws/node-lib.sh
. "${SRC_DIR:-/opt/yawar/src}/deploy/aws/node-lib.sh"
umask 077
work=$(mktemp -d)
mkdir -m 700 "$work/gnupg" "$work/data"

declare -A replicas=()
replacing=no
finish() {
  status=$?
  if [ "$status" -ne 0 ] && [ "$replacing" = yes ]; then
    echo "the restore did not finish: ${!replicas[*]} stay stopped; fix the cause and run it again" >&2
  elif [ "$status" -ne 0 ]; then
    start_writers || true
  fi
  db_tools_stop
  rm -rf "$work"
}
trap finish EXIT
db_tools_start

pg() { pg_exec "$1"; } # <command using $POSTGRES_USER>, stdin passed through
sql() { pg "psql -q -v ON_ERROR_STOP=1 -U \"\$POSTGRES_USER\" -d $1 -tA"; } # <database>, statements on stdin

start_writers() {
  local app
  for app in "${!replicas[@]}"; do
    kubectl -n "$NS" scale "$(workload_kind "$app")" "$app" --replicas="${replicas[$app]}" >/dev/null
  done
}

aws s3 cp --only-show-errors "s3://$BUCKET/$OBJECT" "$work/backup.tar.gpg"
passphrase=$(aws ssm get-parameter --name "$PASSPHRASE_PARAMETER" --with-decryption --query Parameter.Value --output text)
GNUPGHOME="$work/gnupg" gpg --batch --quiet --pinentry-mode loopback --passphrase-fd 3 --decrypt "$work/backup.tar.gpg" \
  3<<<"$passphrase" | tar -C "$work/data" -xf - ||
  { echo "the backup cannot be read: wrong passphrase or damaged file; nothing was changed" >&2; exit 1; }
unset passphrase
GNUPGHOME="$work/gnupg" gpgconf --kill all >/dev/null 2>&1 || true
[ -f "$work/data/rows.tsv" ] || { echo "this file is not a Yawar backup; nothing was changed" >&2; exit 1; }

has_key=$(kubectl -n "$NS" get secret ms-donors-secrets --ignore-not-found \
  -o 'go-template={{with index .data "DONORS_BLOOD_TYPE_KEY"}}yes{{end}}')
[ "$has_key" = yes ] || { echo "the cluster has no blood type key: deploy the environment first" >&2; exit 1; }

declare -A owners=()
for dump in "$work"/data/db/*.dump; do
  db=$(basename "$dump" .dump)
  [[ $db =~ ^[a-z0-9_]+$ ]] || { echo "unexpected database name" >&2; exit 1; }
  owners[$db]=$(sql postgres <<<"select pg_get_userbyid(datdba) from pg_database where datname = '$db';")
  [ -n "${owners[$db]}" ] || { echo "the database $db does not exist here: deploy the environment first" >&2; exit 1; }
done

# keycloak writes to "keycloak"; the service ms-<name> to <name>_db.
for db in "${!owners[@]}"; do
  app=$db
  if [[ $db == *_db ]]; then
    app=ms-${db%_db}
    app=${app//_/-}
  fi
  current=$(kubectl -n "$NS" get "$(workload_kind "$app")" "$app" --ignore-not-found -o 'jsonpath={.spec.replicas}')
  [ -z "$current" ] && continue
  replicas[$app]=$current
  kubectl -n "$NS" scale "$(workload_kind "$app")" "$app" --replicas=0 >/dev/null
  echo "stopped $app"
done

replacing=yes
for db in "${!owners[@]}"; do
  owner=${owners[$db]}
  [[ $owner =~ ^[a-z0-9_]+$ ]] || { echo "unexpected owner name" >&2; exit 1; }
  sql postgres <<SQL
drop database $db with (force);
create database $db owner $owner;
revoke all on database $db from public;
SQL
  pg "pg_restore -U \"\$POSTGRES_USER\" -d $db --no-owner --role=$owner --exit-on-error" <"$work/data/db/$db.dump"
  # Every table has exactly the rows it had in the backup.
  awk -F'\t' -v db="$db" '$1 == db' "$work/data/rows.tsv" >"$work/expected"
  awk -F'\t' '{ printf "select \047%s\047, \047%s\047, count(*) from %s;\n", $1, $2, $2 }' "$work/expected" >"$work/count.sql"
  sql "$db" <"$work/count.sql" | tr '|' '\t' >"$work/actual"
  if ! diff <(sort "$work/expected") <(sort "$work/actual") >/dev/null; then
    echo "database $db: the row counts differ from the backup" >&2
    exit 1
  fi
  echo "database $db restored: $(awk -F'\t' '{ t++; r += $3 } END { printf "%d tables, %d rows", t, r }' "$work/expected") (counts match)"
done

# The restored Keycloak database keeps the administrator password of the backup: the Secret must say the same.
python3 -I -c 'import json, sys
read = lambda p: open(p, encoding="utf-8").read()
json.dump({"stringData": {"KC_BOOTSTRAP_ADMIN_USERNAME": read(sys.argv[1]), "KC_BOOTSTRAP_ADMIN_PASSWORD": read(sys.argv[2])}},
          sys.stdout)' "$work/data/keycloak-admin-user" "$work/data/keycloak-admin-password" >"$work/patch.json"
kubectl -n "$NS" patch secret keycloak-secrets --type merge --patch-file "$work/patch.json" >/dev/null

replacing=no
start_writers
for app in "${!replicas[@]}"; do
  kubectl -n "$NS" rollout status "$(workload_kind "$app")/$app" --timeout=10m >/dev/null
  echo "started $app"
done

# The restored realm is the one of the backup: it carries the bind password of the directory (SVC_KEYCLOAK) and the client
# secrets of the cluster it was taken from. The Job of the deployment applies the realm file again with the Secrets of
# this cluster (YAW-355), as a new Job: what the finished one carries (selector, controller labels, status) is dropped.
if [ -n "${owners[keycloak]:-}" ]; then
  kubectl -n "$NS" get job keycloak-config --ignore-not-found -o json >"$work/job.json"
  if [ -s "$work/job.json" ]; then
    python3 -I -c 'import json, sys
job = json.load(open(sys.argv[1], encoding="utf-8"))
generated = lambda key: key in ("controller-uid", "job-name") or key.startswith("batch.kubernetes.io/")
clean = lambda labels: {key: value for key, value in (labels or {}).items() if not generated(key)}
spec = job["spec"]
spec.pop("selector", None)
template = spec["template"]
template["metadata"] = {"labels": clean(template.get("metadata", {}).get("labels"))}
json.dump({"apiVersion": "batch/v1", "kind": "Job",
           "metadata": {"name": job["metadata"]["name"], "labels": clean(job["metadata"].get("labels"))},
           "spec": spec}, open(sys.argv[2], "w", encoding="utf-8"))' "$work/job.json" "$work/realm-job.json"
    kubectl -n "$NS" replace --force -f "$work/realm-job.json" >/dev/null
    kubectl -n "$NS" wait --for=condition=complete job/keycloak-config --timeout=15m >/dev/null || {
      echo "the realm could not be applied again after the restore, so Keycloak may still hold the directory bind password" \
        "and the client secrets of the backup: see kubectl -n $NS logs job/keycloak-config, then run the restore again" >&2
      exit 1
    }
    echo "keycloak: realm applied again with the Secrets of this cluster (directory bind password, client secrets)"
  else
    echo "WARNING: this cluster has no Job keycloak-config, so the realm was not applied again: deploy the environment again" \
      "to set the directory bind password and the client secrets of this cluster" >&2
  fi
fi

if [ -s "$work/data/n8n-workflows.json" ] && [ -n "$(kubectl -n "$NS" get pod n8n-0 --ignore-not-found -o name)" ]; then
  kubectl -n "$NS" exec -i n8n-0 -c n8n -- sh -c \
    'cat >/tmp/yawar-workflows.json && n8n import:workflow --input=/tmp/yawar-workflows.json >/dev/null 2>&1; s=$?; rm -f /tmp/yawar-workflows.json; exit $s' \
    <"$work/data/n8n-workflows.json" || { echo "the n8n workflows could not be imported" >&2; exit 1; }
  # Its start script publishes the workflow of the repository again.
  kubectl -n "$NS" rollout restart statefulset/n8n >/dev/null
  echo "n8n: workflows imported"
fi

# ms-donors says at start-up whether its key reads the stored blood types (BloodTypeKeyCheck).
line=""
for _ in $(seq 1 "${CHECK_ATTEMPTS:-12}"); do
  line=$(kubectl -n "$NS" logs deployment/ms-donors --tail=2000 2>/dev/null | grep -o 'blood type key check[^"]*' | tail -1 || true)
  [ -n "$line" ] && break
  sleep 5
done
case $line in
  *FAILED*) echo "$line: the key of this environment is not the one of the backup" >&2; exit 1 ;;
  "") echo "WARNING: ms-donors did not report the blood type key check: read a blood type through the API" >&2 ;;
  *) echo "$line" ;;
esac
