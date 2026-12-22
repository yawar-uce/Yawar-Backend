#!/usr/bin/env bash
# Tests of the data of a deployment (YAW-364): the input "data" of deploy.yml (backup | seed), what the runner decides
# (deploy-data.sh, with fakes of the restore, of SSM RunCommand, of aws and of gh), what the node remembers about the data
# of its cluster (deploy/aws/node-data-state.sh, fake kubectl and helm), and the order of the steps of deploy.yml:
# persistent root, root of the environment, certificate of the backup, chart, data, smoke test.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
script=$root/.github/scripts/deploy-data.sh
node=$root/deploy/aws/node-data-state.sh
workflow=$root/.github/workflows/deploy.yml
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export FAKE=$work
mkdir -p "$work/bin"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }
fails() { ! "$@"; }

# --- the runner. The restore and SSM RunCommand are fakes that say what they were asked: $FAKE/calls.
cat >"$work/bin/db-restore" <<'EOF'
#!/usr/bin/env bash
echo "restore ENV=${ENV:-} FILE=${FILE:-} ONLY=${ONLY:-} CONFIRM=${CONFIRM:-} SKIP=${SKIP_BLOOD_KEY_CHECK:-} DB_MODE=${DB_MODE:-} URL=${PUBLIC_URL:-}" >>"$FAKE/calls"
cat "$FAKE/restore-output" 2>/dev/null
exit "$(cat "$FAKE/restore-status" 2>/dev/null || echo 0)"
EOF
cat >"$work/bin/ssm-run" <<'EOF'
#!/usr/bin/env bash
echo "node $1 $(basename "$2") ${*:3}" >>"$FAKE/calls"
cat "$FAKE/node-output" 2>/dev/null
exit "$(cat "$FAKE/node-status" 2>/dev/null || echo 0)"
EOF
# aws: the record of the last backup kept in the bucket ($FAKE/backup-record); gh: successful shutdowns ($FAKE/shutdowns).
cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
case "$1 $2" in
  "ssm get-parameters") [ -z "${AWS_FAILS:-}" ] || exit 254; cat "$FAKE/backup-record" 2>/dev/null || echo None ;;
  *) echo "unexpected aws call: $*" >&2; exit 1 ;;
esac
EOF
cat >"$work/bin/gh" <<'EOF'
#!/usr/bin/env bash
[ -z "${GH_FAILS:-}" ] || exit 1
cat "$FAKE/shutdowns" 2>/dev/null || echo 0
EOF
chmod +x "$work/bin"/*
data() { # <subcommand> [VAR=value...]
  local command=$1
  shift
  rm -f "$work/calls"
  : >"$work/output"
  env ENVIRONMENT=qa INSTANCE=i-0123456789abcdef0 GIT_SHA=abc123 PUBLIC_URL=https://qa.yawar.example \
    GITHUB_OUTPUT="$work/output" DB_RESTORE="$work/bin/db-restore" SSM_RUN="$work/bin/ssm-run" PATH="$work/bin:$PATH" \
    "$@" "$script" "$command" >"$work/log" 2>&1
}
reset() { rm -f "$work/restore-output" "$work/restore-status" "$work/node-output" "$work/node-status" "$work/backup-record" "$work/shutdowns"; }
called() { grep -q -- "$1" "$work/calls" 2>/dev/null; }
not_called() { ! called "$1"; }

# the input
check "without the input (a push) the data is the latest backup" data mode
check "... (data=backup)" contains "data=backup" "$work/output"
check "production starts on its latest backup too" data mode ENVIRONMENT=production DATA=backup
check "qa may keep the seed data" data mode DATA=seed
check "... (data=seed)" contains "data=seed" "$work/output"
check "seed is rejected in production" fails data mode ENVIRONMENT=production DATA=seed
check "... saying why" contains "data=seed is only for qa" "$work/log"
check "... and nothing is written for the next steps" lacks "data=" "$work/output"
check "an unknown value is refused" fails data mode DATA=empty

# the node says whether its cluster is new
reset
echo "data-state: new (this cluster has not received its data yet)" >"$work/node-output"
check "the node is prepared and asked for the state of its data" data prepare
check "... with the commit of the deployment" called "node i-0123456789abcdef0 node-data-state.sh .*GIT_SHA=abc123.*ACTION=prepare"
check "... a new cluster" contains "state=new" "$work/output"
echo "data-state: in-use (origin backup:backups/qa/qa-20261220T031000Z.tar.gpg)" >"$work/node-output"
check "a cluster that has its data says so" data prepare
check "... (in use)" contains "state=in-use" "$work/output"
echo "something else" >"$work/node-output"
check "a node that does not say the state of its data stops the deployment" fails data prepare

# the certificate of the backup, before the chart
reset
check "a new cluster gets the certificate of the latest backup" data tls DATA=backup STATE=new
check "... through the restore, the certificate only, the latest backup" called "restore ENV=qa FILE=latest ONLY=tls CONFIRM=qa SKIP=1 DB_MODE=in-cluster URL=https://qa.yawar.example"
echo 3 >"$work/restore-status"
check "no backup yet is not an error for the certificate" data tls DATA=backup STATE=new
check "... cert-manager will request one" contains "cert-manager will request a new one" "$work/log"
echo 1 >"$work/restore-status"
check "a backup that cannot be read stops the deployment before the chart" fails data tls DATA=backup STATE=new
check "... saying so" contains "::error::" "$work/log"
reset
check "a cluster that has its data keeps its certificate" data tls DATA=backup STATE=in-use
check "... nothing is restored" not_called restore
check "with data=seed no certificate is restored" data tls DATA=seed STATE=new
check "... nothing is restored" not_called restore

# the data, after the chart
reset
echo "Backup: s3://yawar-qa-downloads-123456789012/backups/qa/qa-20261220T031000Z.tar.gpg" >"$work/restore-output"
check "a new cluster gets the latest backup" data restore DATA=backup STATE=new DB_MODE=rds
check "... the whole restore, confirmed for this environment" called "restore ENV=qa FILE=latest ONLY= CONFIRM=qa SKIP=1 DB_MODE=rds"
check "... saying which backup" contains "backups/qa/qa-20261220T031000Z.tar.gpg" "$work/log"
check "a cluster that has its data is not replaced" data restore DATA=backup STATE=in-use
check "... nothing is restored" not_called restore
check "... saying so, and how to replace it on purpose" bash -c 'grep -q "in use" "$1" && grep -q "make db-restore ENV=qa FILE=latest" "$1"' _ "$work/log"
check "data=seed skips the restore" data restore DATA=seed STATE=new
check "... nothing is restored" not_called restore
check "... and the node remembers that this cluster runs on the seed data" called "node-data-state.sh .*ACTION=mark ORIGIN=seed"
check "... saying so" contains "seed data" "$work/log"

# no backup in the bucket
reset
echo 3 >"$work/restore-status"
check "a first deployment with no backup behaves as seed" data restore DATA=backup STATE=new
check "... and says so" bash -c 'grep -q "First deployment of qa" "$1" && grep -q "behaves as data=seed" "$1"' _ "$work/log"
check "... the node remembers it" called "ACTION=mark ORIGIN=seed"
echo "backups/qa/qa-20261220T031000Z.tar.gpg" >"$work/backup-record"
check "an environment that had a backup and has none now is not started with empty data" fails data restore DATA=backup STATE=new
check "... saying that it had backups" contains "had backups before" "$work/log"
check "... and how to put one back" contains "make db-restore ENV=qa FILE=backups/" "$work/log"
check "... the node is not told that the seed data is fine" not_called "ACTION=mark"
rm -f "$work/backup-record"
echo 2 >"$work/shutdowns"
check "... a shutdown that finished counts as a backup too (another account lost the record)" fails data restore DATA=backup STATE=new
check "... saying that it had backups" contains "had backups before" "$work/log"
echo 0 >"$work/shutdowns"
check "if AWS cannot say whether there was a backup, it stops" fails data restore DATA=backup STATE=new AWS_FAILS=1
check "if GitHub cannot say whether there was a shutdown, it stops" fails data restore DATA=backup STATE=new GH_FAILS=1
check "... saying that it could not find out" contains "could not be found out" "$work/log"

# a restore that fails
reset
echo 1 >"$work/restore-status"
cat >"$work/restore-output" <<'EOF'
stopped ms-donors
stopped keycloak
--- stderr ---
database donors_db: the row counts differ from the backup
the restore did not finish: ms-donors keycloak stay stopped; fix the cause and run it again
EOF
check "a failed data restore fails the deployment" fails data restore DATA=backup STATE=new
check "... as an error of the run" contains "::error::" "$work/log"
check "... that names the services it left stopped" bash -c 'grep "^::error::" "$1" | grep -q "ms-donors keycloak stay stopped"' _ "$work/log"
check "... the node is not told that the cluster has its data" not_called "ACTION=mark"
echo "the backup cannot be read: wrong passphrase or damaged file; nothing was changed" >"$work/restore-output"
check "a restore that stopped before changing anything fails the deployment too" fails data restore DATA=backup STATE=new
check "... saying that no service was left stopped" bash -c 'grep "^::error::" "$1" | grep -q "no service was left stopped"' _ "$work/log"

# --- the node: what it remembers about the data of its cluster (ConfigMap yawar-data, $FAKE/origin).
cat >"$work/bin/kubectl" <<'EOF'
#!/usr/bin/env bash
[ "$1" = -n ] && shift 2
case "$1 $2" in
  "get --raw=/readyz") echo ok ;;
  "get configmap") cat "$FAKE/origin" 2>/dev/null || true ;;
  "create namespace") echo "namespace" ;;
  "create configmap") printf '%s\n' "$@" ;;
  "apply -f") value=$(sed -n 's/^--from-literal=origin=//p'); if [ -n "$value" ]; then echo "$value" >"$FAKE/origin"; fi ;;
  "label namespace") : ;;
  *) echo "unexpected kubectl call: $*" >&2; exit 1 ;;
esac
EOF
cat >"$work/bin/helm" <<'EOF'
#!/usr/bin/env bash
[ -f "$FAKE/release" ] || { echo "Error: release: not found" >&2; exit 1; }
printf '{"name":"yawar","info":{"status":"%s"}}\n' "$(cat "$FAKE/release")"
EOF
cat >"$work/bin/git" <<'EOF'
#!/usr/bin/env bash
echo "git $*" >>"$FAKE/git"
EOF
chmod +x "$work/bin"/*
touch "$work/bootstrap.done"
state() { # <action> [VAR=value...]
  local action=$1
  shift
  env ENVIRONMENT=qa GIT_SHA=abc123 ACTION="$action" SRC_DIR="$root" BOOTSTRAP_MARKER="$work/bootstrap.done" \
    REPO_URL=https://example.invalid/repo.git KUBECONFIG="$work/none" PATH="$work/bin:$PATH" "$@" bash "$node" >"$work/log" 2>&1
}
origin() { cat "$work/origin" 2>/dev/null; }
rm -f "$work/origin" "$work/release"
check "a cluster without a release is new" state prepare
check "... it says so" contains "data-state: new" "$work/log"
check "... and remembers that its data is still to come" test "$(origin)" = pending
check "... the sources of the commit are on the node before anything else needs them" contains "checkout -q --force abc123" "$work/git"
echo deployed >"$work/release"
check "a deployment that failed before the data came is still new the next time" state prepare
check "... it says so" contains "data-state: new" "$work/log"
rm -f "$work/origin"
check "an environment that was running before this change has its data" state prepare
check "... it says so" contains "data-state: in-use" "$work/log"
check "... and remembers it" test "$(origin)" = existing
rm -f "$work/origin"
echo failed >"$work/release"
check "a release that never finished is not a running environment" state prepare
check "... (new)" contains "data-state: new" "$work/log"
echo "backup:backups/qa/qa-20261220T031000Z.tar.gpg" >"$work/origin"
check "a cluster that was restored has its data" state prepare
check "... it says so, with the backup" contains "data-state: in-use (origin backup:backups/qa/qa-20261220T031000Z.tar.gpg" "$work/log"
check "... and what it remembers stays" test "$(origin)" = "backup:backups/qa/qa-20261220T031000Z.tar.gpg"
echo pending >"$work/origin"
check "the seed data can be accepted as the data of the cluster" state mark ORIGIN=seed
check "... it is remembered" test "$(origin)" = seed
check "anything else cannot" fails state mark ORIGIN="made up"
check "an unknown action is refused" fails state forget

# --- deploy.yml: the input and the order of the start
commands() { grep -vE '^[[:space:]]*#' "$workflow"; } # comments may say a word; no command may
line() { commands | grep -nF -- "$1" | head -n1 | cut -d: -f1; }
sequence() { # <text>...: each one is in the workflow, after the one before
  local last=0 n text
  for text in "$@"; do
    n=$(line "$text")
    [ -n "$n" ] && [ "$n" -gt "$last" ] || { echo "     out of order or missing: $text"; return 1; }
    last=$n
  done
}
step() { commands | awk -v name="      - name: $1" '$0 == name { on = 1; print; next } on && /^      - / { on = 0 } on'; } # <name>
check "deploy.yml has the input data: backup (default) or seed" bash -c \
  'grep -A8 "^      data:" "$1" | grep -q "options: \[backup, seed\]" && grep -A8 "^      data:" "$1" | grep -q "default: backup"' _ "$workflow"
check "the input is checked before Terraform runs" sequence "deploy-data.sh mode" "install-terraform.sh"
check "the start comes in order: persistent root, root of the environment, certificate, chart, data, smoke test" sequence \
  'persistent apply -input=false "$plan"' 'tf apply -input=false "$plan"' "deploy-data.sh prepare" "deploy-data.sh tls" \
  "deploy/aws/node-deploy.sh" "deploy-data.sh restore" "deploy/aws/smoke.sh"
check "the data step gets the passphrase from the secret of the environment" bash -c 'grep -q "BACKUP_PASSPHRASE: \${{ secrets.BACKUP_PASSPHRASE }}" <<<"$1"' _ "$(step "Restore the data of the latest backup")"
check "... and the choice that was checked" bash -c 'grep -q "DATA: \${{ steps.data.outputs.data }}" <<<"$1"' _ "$(step "Restore the data of the latest backup")"
check "a failed data restore fails the deployment: no step may go on after an error" bash -c '! commands_out=$(grep -vE "^[[:space:]]*#" "$1" | grep -c "continue-on-error") || [ "$commands_out" = 0 ]' _ "$workflow"
check "the passphrase is never an argument" bash -c '! grep -vE "^[[:space:]]*#" "$1" | grep -q "run:.*BACKUP_PASSPHRASE"' _ "$workflow"

if [ "$failures" -ne 0 ]; then echo "$failures check(s) failed"; exit 1; fi
echo "all checks passed"
