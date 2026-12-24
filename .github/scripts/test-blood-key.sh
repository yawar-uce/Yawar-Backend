#!/usr/bin/env bash
# Tests of the blood type key (YAW-245) and of the Secret of ms-notifications (YAW-392) with fake gh, aws and kubectl: no cluster, account or network.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }

# --- create-secrets.sh: a cluster is a directory with one "<secret>.<key>" file per value.
cat >"$work/bin/kubectl" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
[ "$1" = -n ] && shift 2
case "$1 $2" in
  "get secret")
    name=$3
    if [[ " $* " == *" --ignore-not-found "* && " $* " == *" name "* ]]; then
      if ls "$CLUSTER/$name".* >/dev/null 2>&1; then echo "secret/$name"; fi
    else
      key=$(sed -n 's/.*index \.data "\([^"]*\)".*/\1/p' <<<"$*")
      cat "$CLUSTER/$name.$key" 2>/dev/null || true
    fi ;;
  "create -f" | "replace -f")
    python3 -I -c 'import base64, os, sys
name = None
for line in sys.stdin:
    if line.startswith("  name: "):
        name = line.split()[1]
    elif line.startswith("  ") and ": \"" in line:
        key, value = line.strip().split(": ", 1)
        open(os.path.join(os.environ["CLUSTER"], name + "." + key), "wb").write(base64.b64decode(value.strip("\"")))' ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
FAKE
chmod +x "$work/bin/kubectl"

create_secrets() { # <cluster> [KEY=value]; output in $work/out
  mkdir -p "$work/$1"
  env CLUSTER="$work/$1" PATH="$work/bin:$PATH" "${@:2}" \
    "$root/deploy/helm/yawar/create-secrets.sh" qa yawar-qa >"$work/out" 2>&1
}
stored() { cat "$work/$1/ms-donors-secrets.DONORS_BLOOD_TYPE_KEY"; }

given="given-key-0123456789-0123456789-abcdef"
other="other-key-0123456789-0123456789-abcdef"

check "a new cluster takes the key it is given" create_secrets fresh "DONORS_BLOOD_TYPE_KEY=$given"
check "... and stores exactly that one" test "$(stored fresh)" = "$given"
check "... without printing it" lacks "$given" "$work/out"
check "the same key can be deployed again" create_secrets fresh "DONORS_BLOOD_TYPE_KEY=$given"
check "a different key stops the deployment" bash -c '! "$@" >/dev/null 2>&1' _ env CLUSTER="$work/fresh" PATH="$work/bin:$PATH" \
  "DONORS_BLOOD_TYPE_KEY=$other" "$root/deploy/helm/yawar/create-secrets.sh" qa yawar-qa
check "... and the cluster keeps its key" test "$(stored fresh)" = "$given"
create_secrets fresh "DONORS_BLOOD_TYPE_KEY=$other" || true
check "... with a clear error" contains "differs from the key of this cluster" "$work/out"
check "... that shows neither key" lacks "$other" "$work/out"
check "a short key is rejected" bash -c '! "$@" >/dev/null 2>&1' _ env CLUSTER="$work/fresh" PATH="$work/bin:$PATH" \
  DONORS_BLOOD_TYPE_KEY=short "$root/deploy/helm/yawar/create-secrets.sh" qa yawar-qa
check "without one (kind) a cluster generates its own" create_secrets local
generated=$(stored local)
check "... of 32 characters or more" test "${#generated}" -ge 32
create_secrets local
check "... and keeps it" test "$(stored local)" = "$generated"

# --- the Secret of ms-notifications: its key never changes, the bot can, and only production sends real mail.
notifications() { cat "$work/$1/ms-notifications-secrets.$2" 2>/dev/null || true; }
create_secrets chat
contact_key=$(notifications chat NOTIFICATIONS_CONTACT_KEY)
check "ms-notifications gets a contact key of 32 characters or more" test "${#contact_key}" -ge 32
check "... and starts without a bot" test -z "$(notifications chat NOTIFICATIONS_TELEGRAM_BOT_TOKEN)"
create_secrets chat NOTIFICATIONS_TELEGRAM_BOT_TOKEN=change-me-token NOTIFICATIONS_TELEGRAM_BOT_NAME=yawar_bot \
  SMTP_USER=mail@yawar.example SMTP_PASSWORD=change-me-smtp
check "a bot can be added later" test "$(notifications chat NOTIFICATIONS_TELEGRAM_BOT_TOKEN)" = change-me-token
check "... with its name" test "$(notifications chat NOTIFICATIONS_TELEGRAM_BOT_NAME)" = yawar_bot
check "... without printing the token" lacks change-me-token "$work/out"
check "... and the key is kept" test "$(notifications chat NOTIFICATIONS_CONTACT_KEY)" = "$contact_key"
check "qa writes to Mailpit also when the cluster has a mail account" \
  test "$(notifications chat NOTIFICATIONS_SMTP_HOST)" = mailpit
create_secrets chat
check "the bot is kept when it is not given again" test "$(notifications chat NOTIFICATIONS_TELEGRAM_BOT_NAME)" = yawar_bot
in_production() { # [KEY=value]
  mkdir -p "$work/prod"
  env CLUSTER="$work/prod" PATH="$work/bin:$PATH" "$@" "$root/deploy/helm/yawar/create-secrets.sh" production >"$work/out" 2>&1
}
in_production SMTP_USER=mail@yawar.example SMTP_PASSWORD=change-me-smtp || true
check "production sends with the mail account" test "$(notifications prod NOTIFICATIONS_SMTP_USER)" = mail@yawar.example
check "... encrypted" test "$(notifications prod NOTIFICATIONS_SMTP_STARTTLS)" = true
in_production || true
check "... and keeps it at the next deployment" test "$(notifications prod NOTIFICATIONS_SMTP_PASSWORD)" = change-me-smtp

# --- blood-key.sh: never replaces a secret, never prints the value.
cat >"$work/bin/gh" <<'FAKE'
#!/usr/bin/env bash
case "$1 $2" in
  "secret list") cat "$GH_STATE/names" 2>/dev/null || true ;;
  "secret set") cat >"$GH_STATE/value"; echo "$3" >>"$GH_STATE/names" ;;
esac
FAKE
chmod +x "$work/bin/gh"
mkdir -p "$work/gh"
blood_key() { GH_STATE="$work/gh" PATH="$work/bin:$PATH" ENV=qa "$root/.github/scripts/blood-key.sh" "$@" >"$work/out" 2>&1; }

check "blood-key new stores a key" blood_key new
value=$(cat "$work/gh/value")
check "... of 64 characters" test "${#value}" -eq 64
check "... without printing it" lacks "$value" "$work/out"
check "an existing secret is not replaced" bash -c '! "$@" >/dev/null 2>&1' _ env GH_STATE="$work/gh" PATH="$work/bin:$PATH" ENV=qa \
  "$root/.github/scripts/blood-key.sh" new
check "... and keeps its value" test "$(cat "$work/gh/value")" = "$value"
check "an unknown environment is refused" bash -c '! ENV=dev "$0" new >/dev/null 2>&1' "$root/.github/scripts/blood-key.sh"

# --- export: from the cluster to GitHub through SSM. The fake aws runs the node script here.
cat >"$work/bin/aws" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
arg() { local want=$1; shift; while [ $# -gt 1 ]; do [ "$1" = "$want" ] && { echo "$2"; return; }; shift; done; }
case "$1 $2" in
  "sts get-caller-identity") echo ok ;;
  "ec2 describe-instances") echo i-0123456789abcdef0 ;;
  "ssm describe-instance-information") echo Online ;;
  "ssm send-command")
    file=$(arg --parameters "$@")
    python3 -I -c 'import json, sys; print("\n".join(json.load(open(sys.argv[1]))["commands"]))' "${file#file://}" >"$AWS_STATE/commands"
    if sh "$AWS_STATE/commands" >"$AWS_STATE/stdout" 2>"$AWS_STATE/stderr"; then echo Success; else echo Failed; fi >"$AWS_STATE/status"
    echo command-1 ;;
  "ssm get-command-invocation")
    case $(arg --query "$@") in
      Status) cat "$AWS_STATE/status" ;;
      StandardOutputContent) cat "$AWS_STATE/stdout" ;;
      StandardErrorContent) cat "$AWS_STATE/stderr" ;;
    esac ;;
  "ssm put-parameter")
    file=$(arg --cli-input-json "$@")
    python3 -I -c 'import json, sys; sys.stdout.write(json.load(open(sys.argv[1]))["Value"])' "${file#file://}" >"$AWS_STATE/parameter" ;;
  "ssm get-parameter") cat "$AWS_STATE/parameter" ;;
  "ssm delete-parameter") rm -f "$AWS_STATE/parameter" ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
FAKE
chmod +x "$work/bin/aws"
export_from() { # <cluster>
  rm -rf "$work/gh" "$work/aws"
  mkdir -p "$work/gh" "$work/aws" "$work/$1"
  env GH_STATE="$work/gh" AWS_STATE="$work/aws" CLUSTER="$work/$1" SRC_DIR="$root" POLL_S=0 PATH="$work/bin:$PATH" ENV=qa \
    "$root/.github/scripts/blood-key.sh" export >"$work/out" 2>&1
}

check "export copies the key of the cluster to GitHub" export_from fresh
check "... exactly as it is" test "$(cat "$work/gh/value")" = "$given"
check "... without printing it" lacks "$given" "$work/out"
check "... without putting it in the SSM command" lacks "$given" "$work/aws/commands"
check "... and deletes the SSM parameter" test ! -e "$work/aws/parameter"
if export_from empty; then failures=$((failures + 1)); echo "FAIL a cluster without a key stores nothing"; else echo "ok   a cluster without a key stores nothing"; fi
check "... and says to create one" contains "NO_KEY" "$work/out"
check "... leaving GitHub untouched" test ! -e "$work/gh/value"

[ "$failures" -eq 0 ] || { echo "$failures test(s) failed"; exit 1; }
echo "All blood key tests passed."
