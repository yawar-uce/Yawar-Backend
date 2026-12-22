#!/usr/bin/env bash
# Tests of the stable secrets of create-secrets.sh (YAW-355) with a fake kubectl and a fake aws: no cluster, account or
# network. An environment is destroyed and recreated between lab sessions; the secrets that the restored data depends on
# must come back the same: the Kubernetes Secret if it exists, otherwise the SSM SecureString
# /yawar/<env>/secrets/<name>, otherwise generated and stored there. Every other secret never touches SSM.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
script=$root/deploy/helm/yawar/create-secrets.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
mkdir -p "$work/bin" "$work/kind-bin"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
eq() { [ "$1" = "$2" ]; }
differ() { [ "$1" != "$2" ]; }
contains() { grep -qF -- "$1" "$2"; }
lacks() { ! grep -qF -- "$1" "$2"; }

# A cluster is a directory with one "<secret>.<key>" file per value.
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
# SSM is a directory with one file per parameter ("/" written as "%"). Only what create-secrets.sh may use is answered:
# a decrypted read by name, and a write of a SecureString whose value comes on stdin. Every call is logged with its
# arguments, which must never hold a value.
cat >"$work/bin/aws" <<'FAKE'
#!/usr/bin/env bash
set -euo pipefail
arg() { local want=$1; shift; while [ $# -gt 1 ]; do [ "$1" = "$want" ] && { echo "$2"; return; }; shift; done; }
mkdir -p "$SSM/store"
printf '%s\n' "$*" >>"$SSM/calls"
[ -z "${SSM_DOWN:-}" ] || { echo "An error occurred (AccessDeniedException) when calling the operation" >&2; exit 254; }
if [ -n "${SSM_READ_ONLY:-}" ] && [ "$2" = put-parameter ]; then
  echo "An error occurred (AccessDeniedException) when calling the PutParameter operation" >&2
  exit 254
fi
case "$1 $2" in
  "ssm get-parameters")
    [[ " $* " == *" --with-decryption "* ]] || { echo "read without --with-decryption" >&2; exit 1; }
    python3 -I -c 'import json, os, sys
name = sys.argv[1]
path = os.path.join(os.environ["SSM"], "store", name.replace("/", "%"))
if os.path.exists(path):
    answer = {"Parameters": [{"Name": name, "Type": "SecureString", "Value": open(path, encoding="utf-8").read()}], "InvalidParameters": []}
else:
    answer = {"Parameters": [], "InvalidParameters": [name]}
json.dump(answer, sys.stdout)' "$(arg --names "$@")" ;;
  "ssm put-parameter")
    [ "$(arg --cli-input-json "$@")" = file:///dev/stdin ] || { echo "the value must come on stdin" >&2; exit 1; }
    python3 -I -c 'import json, os, sys
request = json.load(sys.stdin)
if request.get("Type") != "SecureString":
    sys.exit("not a SecureString")
path = os.path.join(os.environ["SSM"], "store", request["Name"].replace("/", "%"))
if os.path.exists(path) and not request.get("Overwrite"):
    sys.exit("An error occurred (ParameterAlreadyExists)")
open(path, "w", encoding="utf-8").write(request["Value"])
open(os.path.join(os.environ["SSM"], "puts"), "a").write(request["Name"] + "\n")' ;;
  *) echo "unexpected: $*" >&2; exit 1 ;;
esac
FAKE
# kind and local runs: no AWS at all. This aws fails and leaves a trace if it is ever called.
cp "$work/bin/kubectl" "$work/kind-bin/kubectl"
cat >"$work/kind-bin/aws" <<'FAKE'
#!/usr/bin/env bash
echo "$*" >>"$KIND_AWS_CALLS"
exit 1
FAKE
chmod +x "$work/bin/kubectl" "$work/bin/aws" "$work/kind-bin/kubectl" "$work/kind-bin/aws"
export KIND_AWS_CALLS=$work/kind-aws-calls

# deploy <cluster> <ssm> [KEY=value...]: as the node of an AWS environment does; output in $work/out
deploy() {
  local cluster=$1 ssm=$2
  shift 2
  mkdir -p "$work/$cluster" "$work/$ssm"
  env CLUSTER="$work/$cluster" SSM="$work/$ssm" PATH="$work/bin:$PATH" SECRETS_STORE=ssm "$@" \
    "$script" "${ENVIRONMENT_OF_TEST:-qa}" "yawar-${ENVIRONMENT_OF_TEST:-qa}" >"$work/out" 2>&1
}
refused() { ! deploy "$@"; }
# local_run <cluster>: as kind does, without SECRETS_STORE
local_run() {
  mkdir -p "$work/$1"
  env CLUSTER="$work/$1" PATH="$work/kind-bin:$PATH" "$script" qa yawar-qa >"$work/out" 2>&1
}
in_cluster() { cat "$work/$1/$2.$3"; }                                          # <cluster> <secret> <key>
parameter() { cat "$work/$1/store/%yawar%${3:-qa}%secrets%$2"; }                # <ssm> <name> [env]
samba_field() { parameter "$1" samba-ad-secrets | python3 -I -c 'import json, sys; sys.stdout.write(json.load(sys.stdin)[sys.argv[1]])' "$2"; }
puts() { if [ -f "$work/$1/puts" ]; then wc -l <"$work/$1/puts" | tr -d ' '; else echo 0; fi; }
# The four stable values of a cluster, one per line (passwords.env as its checksum).
stable_of() {
  in_cluster "$1" n8n-secrets N8N_ENCRYPTION_KEY; echo
  in_cluster "$1" mosquitto-secrets MQTT_SENSOR_PASSWORD; echo
  in_cluster "$1" mosquitto-secrets MQTT_INGESTOR_PASSWORD; echo
  in_cluster "$1" samba-ad-secrets AD_ADMIN_PASSWORD; echo
  in_cluster "$1" samba-ad-secrets SVC_KEYCLOAK; echo
  in_cluster "$1" samba-ad-secrets passwords.env | sha256sum
}
# No stable value of <cluster> appears in <file>.
hides() { # <cluster> <file>
  local value
  for value in "$(in_cluster "$1" n8n-secrets N8N_ENCRYPTION_KEY)" "$(in_cluster "$1" mosquitto-secrets MQTT_SENSOR_PASSWORD)" \
    "$(in_cluster "$1" mosquitto-secrets MQTT_INGESTOR_PASSWORD)" "$(in_cluster "$1" samba-ad-secrets AD_ADMIN_PASSWORD)" \
    "$(in_cluster "$1" samba-ad-secrets SVC_KEYCLOAK)"; do
    [ -n "$value" ] || return 1
    lacks "$value" "$2" || return 1
  done
}
names="MQTT_INGESTOR_PASSWORD MQTT_SENSOR_PASSWORD N8N_ENCRYPTION_KEY samba-ad-secrets"
stored_names() { find "$work/$1/store" -type f -printf '%f\n' | sed 's/.*%//' | LC_ALL=C sort | tr '\n' ' ' | sed 's/ $//'; }
only_stable_names_called() { # <ssm>: every aws call names one of the four parameters and nothing else
  ! grep -vE -- "(--names|--name) /yawar/qa/secrets/(MQTT_INGESTOR_PASSWORD|MQTT_SENSOR_PASSWORD|N8N_ENCRYPTION_KEY|samba-ad-secrets)( |$)|^ssm put-parameter --cli-input-json file:///dev/stdin$" "$work/$1/calls" | grep -q .
}

# --- kind and local: no AWS ---
check "kind: the secrets are created without AWS" local_run kind
check "... and aws is never called" test ! -e "$KIND_AWS_CALLS"
kind_before=$(stable_of kind)
local_run kind
check "... and a second run keeps them" eq "$(stable_of kind)" "$kind_before"

# --- generated and written once ---
check "a first environment generates the stable secrets" deploy first ssm
check "... and stores exactly the four of the list in SSM" eq "$(stored_names ssm 2>/dev/null)" "$names"
check "... written once each" eq "$(puts ssm)" 4
check "SSM holds the encryption key of n8n of the cluster" eq "$(parameter ssm N8N_ENCRYPTION_KEY 2>/dev/null)" "$(in_cluster first n8n-secrets N8N_ENCRYPTION_KEY)"
check "SSM holds the MQTT password of the sensors" eq "$(parameter ssm MQTT_SENSOR_PASSWORD 2>/dev/null)" "$(in_cluster first mosquitto-secrets MQTT_SENSOR_PASSWORD)"
check "SSM holds the MQTT password of the ingestor" eq "$(parameter ssm MQTT_INGESTOR_PASSWORD 2>/dev/null)" "$(in_cluster first mosquitto-secrets MQTT_INGESTOR_PASSWORD)"
check "... which is the one ms-cold-chain connects with" eq "$(in_cluster first ms-cold-chain-secrets MQTT_PASSWORD)" "$(in_cluster first mosquitto-secrets MQTT_INGESTOR_PASSWORD)"
check "SSM holds the administrator password of the directory" eq "$(samba_field ssm AD_ADMIN_PASSWORD 2>/dev/null)" "$(in_cluster first samba-ad-secrets AD_ADMIN_PASSWORD)"
check "SSM holds the bind password of Keycloak" eq "$(samba_field ssm SVC_KEYCLOAK 2>/dev/null)" "$(in_cluster first samba-ad-secrets SVC_KEYCLOAK)"
check "SSM holds the passwords of the directory users" eq "$(samba_field ssm passwords.env 2>/dev/null)" "$(in_cluster first samba-ad-secrets passwords.env)"
check "passwords.env has the bind account and the ten users" eq "$(in_cluster first samba-ad-secrets passwords.env | grep -c '=')" 11
check "... with the bind password of the Secret" eq "$(in_cluster first samba-ad-secrets passwords.env | sed -n 's/^SVC_KEYCLOAK=//p')" "$(in_cluster first samba-ad-secrets SVC_KEYCLOAK)"
check "no value is printed" hides first "$work/out"
check "no value is an argument of aws" hides first "$work/ssm/calls"
check "a non-stable secret never touches SSM: only the four names are read or written" only_stable_names_called ssm
first=$(stable_of first)
check "deploying again changes nothing in the cluster" deploy first ssm
check "... the stable secrets are the same" eq "$(stable_of first)" "$first"
check "... and nothing is written to SSM again" eq "$(puts ssm)" 4

# --- read from SSM into a new cluster (the environment was destroyed and recreated) ---
check "a recreated environment deploys" deploy second ssm
check "... with the stable secrets of the first one, read from SSM" eq "$(stable_of second)" "$first"
check "... without writing to SSM" eq "$(puts ssm)" 4
check "... and without printing them" hides second "$work/out"
check "its other secrets are new (RabbitMQ)" differ "$(in_cluster second rabbitmq-secrets RABBITMQ_DEFAULT_PASS)" "$(in_cluster first rabbitmq-secrets RABBITMQ_DEFAULT_PASS)"
check "its other secrets are new (Keycloak administrator)" differ "$(in_cluster second keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD)" "$(in_cluster first keycloak-secrets KC_BOOTSTRAP_ADMIN_PASSWORD)"

# --- kept from the cluster ---
local_run old # an environment deployed before YAW-355: its Secrets exist, SSM is empty
old=$(stable_of old)
check "an environment that already runs deploys" deploy old ssm-old
check "... keeps its stable secrets" eq "$(stable_of old)" "$old"
check "... and copies them to SSM, so they survive its destruction" eq "$(stored_names ssm-old 2>/dev/null)" "$names"
check "... exactly as they are (n8n)" eq "$(parameter ssm-old N8N_ENCRYPTION_KEY 2>/dev/null)" "$(in_cluster old n8n-secrets N8N_ENCRYPTION_KEY)"
check "... exactly as they are (bind password)" eq "$(samba_field ssm-old SVC_KEYCLOAK 2>/dev/null)" "$(in_cluster old samba-ad-secrets SVC_KEYCLOAK)"
deploy old ssm-old
check "... once" eq "$(puts ssm-old)" 4
check "the cluster wins over a different value in SSM" deploy old ssm
check "... it keeps its own" eq "$(stable_of old)" "$old"
check "... SSM follows the cluster (the data in use was written with it)" eq "$(parameter ssm N8N_ENCRYPTION_KEY)" "$(in_cluster old n8n-secrets N8N_ENCRYPTION_KEY)"
check "... and the deployment says so" contains "differs from the cluster" "$work/out"
check "... as a warning that GitHub shows, naming the secret" contains "::warning::Stable secret N8N_ENCRYPTION_KEY:" "$work/out"
check "... one for each of the four" eq "$(grep -c '^::warning::Stable secret ' "$work/out")" 4
check "... without printing a value" hides old "$work/out"

# --- SSM cannot be read: nothing is generated in its place ---
check "without access to SSM the deployment stops" refused blocked ssm-blocked SSM_DOWN=1
check "... saying why" contains "SSM" "$work/out"
check "... before any Secret is created" eq "$(find "$work/blocked" -type f | wc -l | tr -d ' ')" 0
mkdir -p "$work/ssm-bad/store"
echo '{"SVC_KEYCLOAK":"only-one-field"}' >"$work/ssm-bad/store/%yawar%qa%secrets%samba-ad-secrets"
check "a directory parameter without its three fields stops the deployment" refused bad ssm-bad
check "... before any Secret is created" eq "$(find "$work/bad" -type f | wc -l | tr -d ' ')" 0
check "an unknown store is refused" refused other ssm-other SECRETS_STORE=vault

# --- the node may read SSM but not write it (docs/DEPLOYMENT.md, First deployment) ---
local_run readonly-old
readonly_old=$(stable_of readonly-old)
check "a running environment whose node cannot write to SSM still deploys" deploy readonly-old ssm-readonly SSM_READ_ONLY=1
check "... keeps its stable secrets" eq "$(stable_of readonly-old)" "$readonly_old"
check "... and warns that they are not in SSM yet, naming each" eq "$(grep -c '^::warning::Stable secret .* could not be copied to SSM' "$work/out")" 4
check "... without printing a value" hides readonly-old "$work/out"
check "a new environment whose node cannot write to SSM stops" refused readonly-new ssm-readonly SSM_READ_ONLY=1
check "... before any Secret is created" eq "$(find "$work/readonly-new" -type f | wc -l | tr -d ' ')" 0
check "... and names the fallback" contains "--ssm-only" "$work/out"
# The fallback: someone with the credentials of the account (the runner, the PC) writes them; no cluster is needed.
mkdir -p "$work/only-bin"
cat >"$work/only-bin/kubectl" <<'FAKE'
#!/usr/bin/env bash
echo "kubectl must not be called: $*" >&2
exit 1
FAKE
cp "$work/bin/aws" "$work/only-bin/aws"
chmod +x "$work/only-bin/kubectl" "$work/only-bin/aws"
ssm_only() { # <ssm>
  mkdir -p "$work/$1"
  env SSM="$work/$1" PATH="$work/only-bin:$PATH" "$script" qa --ssm-only >"$work/out" 2>&1
}
check "the fallback writes the four parameters without a cluster" ssm_only ssm-fallback
check "... exactly the four" eq "$(stored_names ssm-fallback 2>/dev/null)" "$names"
check "... without printing them" lacks "$(parameter ssm-fallback N8N_ENCRYPTION_KEY 2>/dev/null || echo missing)" "$work/out"
ssm_only ssm-fallback || true
check "... once: a second run writes nothing" eq "$(puts ssm-fallback)" 4
check "the new environment then deploys with a node that only reads" deploy readonly-new ssm-fallback SSM_READ_ONLY=1
check "... with the secrets of the fallback" eq "$(in_cluster readonly-new n8n-secrets N8N_ENCRYPTION_KEY 2>/dev/null)" "$(parameter ssm-fallback N8N_ENCRYPTION_KEY 2>/dev/null || echo missing)"
check "... and the bind password of the fallback" eq "$(in_cluster readonly-new samba-ad-secrets SVC_KEYCLOAK 2>/dev/null)" "$(samba_field ssm-fallback SVC_KEYCLOAK 2>/dev/null || echo missing)"

# --- the warnings reach the job summary, and the promotion runs these checks ---
deploy_yml=$root/.github/workflows/deploy.yml
check "deploy.yml keeps the output of the node deployment" contains 'deploy/aws/node-deploy.sh' "$deploy_yml"
check "deploy.yml writes the warnings of the node to the job summary" bash -c \
  'sed -n "/- name: Summary/,\$p" "$1" | grep -qF "::warning::"' _ "$deploy_yml"
check "... from the log of the node deployment" bash -c \
  'grep -qF "tee \"\$RUNNER_TEMP/node-deploy.log\"" "$1" && sed -n "/- name: Summary/,\$p" "$1" | grep -qF "node-deploy.log"' _ "$deploy_yml"
tests_of_promotion=$("$root/.github/scripts/release-parts.sh" scripts-tests unit 2>/dev/null; "$root/.github/scripts/release-parts.sh" scripts-tests functional 2>/dev/null)
check "the promotion to production runs the stable secrets test" grep -qF "test-stable-secrets.sh" <<<"$tests_of_promotion"
check "the promotion to production runs the linters" grep -qF "lint-scripts.sh" <<<"$tests_of_promotion"

# --- each environment has its own parameters ---
ENVIRONMENT_OF_TEST=production deploy production ssm-production SMTP_USER=someone@example.com SMTP_PASSWORD=app-password || true
check "production stores under /yawar/production/secrets/" eq "$(parameter ssm-production N8N_ENCRYPTION_KEY production 2>/dev/null)" "$(in_cluster production n8n-secrets N8N_ENCRYPTION_KEY 2>/dev/null)"

# --- who turns it on ---
check "the node of an AWS environment uses SSM" contains 'SECRETS_STORE=ssm "$SRC_DIR/deploy/helm/yawar/create-secrets.sh"' "$root/deploy/aws/node-deploy.sh"
check "kind does not" lacks "SECRETS_STORE" "$root/deploy/kind/helm-install.sh"
check "the blood type key stays out of SSM" lacks "DONORS_BLOOD_TYPE_KEY" <(grep -n "stable " "$script" || true)

[ "$failures" -eq 0 ] || { echo "$failures check(s) failed"; exit 1; }
echo "all checks passed"
