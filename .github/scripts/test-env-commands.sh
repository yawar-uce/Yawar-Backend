#!/usr/bin/env bash
# Tests of the two commands of the PC that start and stop an environment (YAW-365), with a fake aws and a fake gh:
#   make aws-secrets (aws-secrets.sh): which AWS profile it takes, the AWS account of the profile against the variable
#     AWS_ACCOUNT_ID of the GitHub environment before any secret is written, and DATA=backup|seed for the deployment;
#   make env-down (env-down.sh): it starts environment-down.yml, follows the run, prints the data the environment had
#     and the name of the backup, and downloads the backup with its .sha256 after verifying the SHA-256 (DOWNLOAD=0: no).
# No AWS and no GitHub: nothing here can start or destroy anything.
set -euo pipefail

root=$(cd "$(dirname "$0")/../.." && pwd)
secrets=$root/.github/scripts/aws-secrets.sh
down=$root/.github/scripts/env-down.sh
work=$(mktemp -d)
trap 'rm -rf "$work"' EXIT
export FAKE=$work
mkdir -p "$work/bin" "$work/s3" "$work/backups"
failures=0

check() { # <description> <command...>
  local description=$1
  shift
  if "$@"; then echo "ok   $description"; else echo "FAIL $description"; failures=$((failures + 1)); fi
}
contains() { grep -qF -- "$1" "$2" 2>/dev/null; }
lacks() { ! grep -qF -- "$1" "$2" 2>/dev/null; }
fails() { ! "$@"; }
absent() { [ ! -e "$1" ]; }

# aws: the account of each profile is the file $FAKE/account.<profile>; $FAKE/expired makes every call fail as the lab
# does after a session; the bucket is the folder $FAKE/s3/<bucket>/. Every call is written to $FAKE/aws-calls.
cat >"$work/bin/aws" <<'EOF'
#!/usr/bin/env bash
profile=${AWS_PROFILE:-none}
previous=
for argument in "$@"; do
  if [ "$previous" = --profile ]; then profile=$argument; fi
  previous=$argument
done
echo "aws[$profile] $*" >>"$FAKE/aws-calls"
case "$1 $2" in
  "sts get-caller-identity")
    [ ! -f "$FAKE/expired" ] || { echo "An error occurred (ExpiredToken) when calling the GetCallerIdentity operation" >&2; exit 254; }
    cat "$FAKE/account.$profile" ;;
  "configure get") echo "value-of-$3-of-$profile" ;;
  "s3 cp")
    source=${4#s3://}
    [ -f "$FAKE/s3/$source" ] || { echo "fatal error: An error occurred (404) when calling the HeadObject operation" >&2; exit 1; }
    cp "$FAKE/s3/$source" "$5" ;;
  *) echo "unexpected aws call: $*" >&2; exit 1 ;;
esac
EOF
# gh: the variable AWS_ACCOUNT_ID is the file $FAKE/variable (no file: not set); a secret that is written is a line of
# $FAKE/secrets; the last run of environment-down.yml is $FAKE/run-id, and starting the workflow makes the next one
# unless $FAKE/no-run exists; the run ends as $FAKE/run-status says and its log is $FAKE/run-log.
cat >"$work/bin/gh" <<'EOF'
#!/usr/bin/env bash
echo "gh $*" >>"$FAKE/gh-calls"
case "$1 $2" in
  "variable list") [ ! -f "$FAKE/github-down" ] || exit 1; cat "$FAKE/variable" 2>/dev/null || true ;;
  "secret set") echo "$3 env=$5 repo=$7 value=$(cat)" >>"$FAKE/secrets" ;;
  "workflow run")
    case $3 in
      environment-down.yml) [ -f "$FAKE/no-run" ] || echo $(($(cat "$FAKE/run-id") + 1)) >"$FAKE/run-id" ;;
    esac ;;
  "run list") cat "$FAKE/run-id" ;;
  "run watch") echo "watching run $3"; exit "$(cat "$FAKE/run-status" 2>/dev/null || echo 0)" ;;
  "run view") cat "$FAKE/run-log" ;;
  *) echo "unexpected gh call: $*" >&2; exit 1 ;;
esac
EOF
chmod +x "$work/bin"/*

account_qa=111111111111
account_production=222222222222
profiles() { # <name>...: the profiles of the credentials file (only their headers; no key is ever in it)
  : >"$work/credentials"
  local name
  for name in "$@"; do printf '[%s]\n' "$name" >>"$work/credentials"; done
}
reset() {
  rm -f "$work"/aws-calls "$work"/gh-calls "$work"/secrets "$work"/expired "$work"/variable "$work"/github-down \
    "$work"/no-run "$work"/run-status "$work"/run-log
  rm -rf "$work/backups" "$work/s3"
  mkdir -p "$work/backups" "$work/s3"
  echo 100 >"$work/run-id"
  echo "$account_qa" >"$work/account.qa"
  echo "$account_qa" >"$work/account.default"
  echo "$account_production" >"$work/account.production"
  echo "$account_qa" >"$work/account.lab-a"
  profiles default qa production
}
run() { # <script> [VAR=value...]: without AWS_PROFILE, ENV, DATA, DEPLOY, DOWNLOAD or CONFIRM of whoever runs the test
  local script=$1
  shift
  env -u AWS_PROFILE -u ENV -u DATA -u DEPLOY -u DOWNLOAD -u CONFIRM -u AWS_ACCESS_KEY_ID \
    AWS_SHARED_CREDENTIALS_FILE="$work/credentials" AWS_CONFIG_FILE="$work/config" BACKUP_DIR="$work/backups" \
    POLL_S=0 PATH="$work/bin:$PATH" "$@" "$script" >"$work/log" 2>&1 </dev/null
}
aws_secrets() { run "$secrets" "$@"; }
env_down() { run "$down" "$@"; }
written() { if [ -f "$work/secrets" ]; then grep -c . "$work/secrets" || true; else echo 0; fi; }
gh_called() { grep -q -- "$1" "$work/gh-calls" 2>/dev/null; }
gh_not_called() { ! gh_called "$1"; }
aws_called() { grep -q -- "$1" "$work/aws-calls" 2>/dev/null; }

# ================================================================== make aws-secrets
# --- which profile
reset
echo "$account_qa" >"$work/variable"
check "AWS_PROFILE, when given, is the profile" aws_secrets ENV=qa AWS_PROFILE=lab-a
check "... (its credentials are the ones stored)" contains "value-of-aws_session_token-of-lab-a" "$work/secrets"
check "... also when a profile named like the environment exists" lacks "of-qa" "$work/secrets"
reset
echo "$account_qa" >"$work/variable"
check "without AWS_PROFILE, the profile named like the environment" aws_secrets ENV=qa
check "... (qa)" contains "value-of-aws_access_key_id-of-qa" "$work/secrets"
check "... saying which profile it took" contains "profile 'qa'" "$work/log"
reset
echo "$account_production" >"$work/variable"
check "... (production)" aws_secrets ENV=production
check "... its credentials" contains "value-of-aws_secret_access_key-of-production" "$work/secrets"
reset
profiles default
echo "$account_qa" >"$work/variable"
check "without AWS_PROFILE and without a profile named like the environment, default" aws_secrets ENV=qa
check "... (default)" contains "value-of-aws_access_key_id-of-default" "$work/secrets"
reset
profiles default
printf '[profile qa]\nregion = us-east-1\n' >"$work/config"
echo "$account_qa" >"$work/variable"
check "a profile of the config file counts too" aws_secrets ENV=qa
check "... (qa)" contains "value-of-aws_access_key_id-of-qa" "$work/secrets"
rm -f "$work/config"

# --- the account of the profile against the one the environment expects
reset
echo "$account_qa" >"$work/variable"
check "the account of the profile is the one of the environment: the secrets are written" aws_secrets ENV=qa
check "... the three credentials, in the backend and the frontend" test "$(written)" = 6
check "... each by its name" bash -c 'for n in AWS_ACCESS_KEY_ID AWS_SECRET_ACCESS_KEY AWS_SESSION_TOKEN; do
  grep -q "^$n env=qa repo=yawar-uce/Yawar-Backend " "$1" && grep -q "^$n env=qa repo=yawar-uce/Yawar-Frontend " "$1" || exit 1; done' _ "$work/secrets"
check "... no value is printed" lacks "value-of-" "$work/log"
check "... no value is an argument" lacks "value-of-" "$work/gh-calls"
check "... and the deployment is started on the branch of the environment" gh_called "workflow run deploy.yml --ref qa"
check "... the variable is read from the GitHub environment" gh_called "variable list --env qa --repo yawar-uce/Yawar-Backend"
reset
echo "$account_production" >"$work/variable"
check "production writes to the backend only" aws_secrets ENV=production
check "... (three secrets)" test "$(written)" = 3
check "... none in the frontend" lacks "Yawar-Frontend" "$work/secrets"

reset
echo "$account_production" >"$work/variable"
check "another account stops it" fails aws_secrets ENV=qa
check "... nothing is written" test "$(written)" = 0
check "... nothing is deployed" gh_not_called "workflow run"
check "... naming the account of the profile" contains "$account_qa" "$work/log"
check "... and the one the environment expects" contains "$account_production" "$work/log"
check "... and saying that nothing was written" contains "Nothing was written" "$work/log"

reset
check "no AWS_ACCOUNT_ID yet (a first run): it goes on" aws_secrets ENV=qa
check "... printing the account of the profile" contains "$account_qa" "$work/log"
check "... and how to set the variable" contains "gh variable set AWS_ACCOUNT_ID --env qa --repo yawar-uce/Yawar-Backend --body $account_qa" "$work/log"
check "... the secrets are written" test "$(written)" = 6
check "... and the variable is never set by the script" gh_not_called "variable set"
check "the scripts never set a variable" bash -c '! grep -n "gh variable set" "$1" "$2" "$3" | grep -v "echo\|#"' _ \
  "$secrets" "$down" "$root/.github/scripts/aws-account.sh"

reset
echo "$account_qa" >"$work/variable"
touch "$work/github-down"
check "a GitHub that cannot be asked for the variable stops it" fails aws_secrets ENV=qa
check "... nothing is written" test "$(written)" = 0
check "... saying why" contains "could not be read" "$work/log"

# --- expired credentials
reset
echo "$account_qa" >"$work/variable"
touch "$work/expired"
check "expired credentials stop it" fails aws_secrets ENV=qa
check "... with the message of the deployment" contains "The AWS credentials are expired." "$work/log"
check "... naming the profile" contains "profile 'qa'" "$work/log"
check "... nothing is written" test "$(written)" = 0
check "... nothing is deployed" gh_not_called "workflow run"

# --- DATA
reset
echo "$account_qa" >"$work/variable"
check "without DATA the deployment decides (its default)" aws_secrets ENV=qa
check "... (no input)" gh_not_called "data="
reset
echo "$account_qa" >"$work/variable"
check "DATA=seed starts qa on the seed data" aws_secrets ENV=qa DATA=seed
check "... as the input of the deployment" gh_called "workflow run deploy.yml --ref qa --repo yawar-uce/Yawar-Backend -f data=seed"
reset
echo "$account_production" >"$work/variable"
check "DATA=backup is passed too" aws_secrets ENV=production DATA=backup
check "... (data=backup)" gh_called "workflow run deploy.yml --ref production --repo yawar-uce/Yawar-Backend -f data=backup"
reset
echo "$account_production" >"$work/variable"
check "DATA=seed is refused in production" fails aws_secrets ENV=production DATA=seed
check "... saying why" contains "data=seed is only for qa" "$work/log"
check "... before anything is written" test "$(written)" = 0
check "... or asked" absent "$work/aws-calls"
reset
check "an unknown DATA is refused" fails aws_secrets ENV=qa DATA=empty
check "... before anything is written" test "$(written)" = 0
reset
check "DATA with DEPLOY=0 is refused: nothing would use it" fails aws_secrets ENV=qa DATA=seed DEPLOY=0
check "... before anything is written" test "$(written)" = 0
reset
echo "$account_qa" >"$work/variable"
check "DEPLOY=0 writes the credentials only" aws_secrets ENV=qa DEPLOY=0
check "... (written)" test "$(written)" = 6
check "... (not deployed)" gh_not_called "workflow run"
reset
check "an unknown environment is refused" fails aws_secrets ENV=dev

# ================================================================== make env-down
sha_of() { sha256sum "$1" | cut -d' ' -f1; }
bucket=yawar-qa-downloads-$account_qa
name=qa-20261222T050000Z.tar.gpg
# A shutdown that finished: the backup of the run is in the bucket with its .sha256, and the log of the run says so.
finished() { # [<sha the run reports>]
  reset
  echo "$account_qa" >"$work/variable"
  mkdir -p "$work/s3/$bucket/backups/qa"
  echo "an encrypted backup" >"$work/s3/$bucket/backups/qa/$name"
  local sha
  sha=$(sha_of "$work/s3/$bucket/backups/qa/$name")
  printf '%s  %s\n' "$sha" "$name" >"$work/s3/$bucket/backups/qa/$name.sha256"
  sha=${1:-$sha}
  printf 'down\tClose the ways in and wait for the brokers to drain\t2026-12-22T05:00:01.0000000Z data-state: backup:backups/qa/qa-20261220T031000Z.tar.gpg\n' >"$work/run-log"
  printf 'down\tBack up\t2026-12-22T05:10:00.0000000Z Backup kept: s3://%s/backups/qa/%s (SHA-256 verified in the bucket). Without the passphrase it cannot be read.\n' "$bucket" "$name" >>"$work/run-log"
  printf 'down\tVerify the backup in the bucket\t2026-12-22T05:11:00.0000000Z Verified: s3://%s/backups/qa/%s is the latest backup of qa and has the SHA-256 %s.\n' "$bucket" "$name" "$sha" >>"$work/run-log"
}

finished
check "the shutdown of qa is started and followed" env_down ENV=qa CONFIRM=qa
check "... the workflow, for that environment, from its branch" gh_called "workflow run environment-down.yml --ref qa --repo yawar-uce/Yawar-Backend -f environment=qa"
check "... the run it started, not an earlier one" gh_called "run watch 101 "
check "... failing with the run" gh_called "run watch 101 .*--exit-status"
check "... it prints the data the environment had" contains "backup:backups/qa/qa-20261220T031000Z.tar.gpg" "$work/log"
check "... and the name of the backup" contains "Backup: $name" "$work/log"
check "... the backup is downloaded to backups/" cmp -s "$work/s3/$bucket/backups/qa/$name" "$work/backups/$name"
check "... with its .sha256" cmp -s "$work/s3/$bucket/backups/qa/$name.sha256" "$work/backups/$name.sha256"
check "... only the owner reads it" test "$(stat -c %a "$work/backups/$name")" = 600
check "... and only then it reports success" bash -c 'tail -n1 "$1" | grep -q "is shut down"' _ "$work/log"
check "... no secret is written by a shutdown" test "$(written)" = 0
check "... with the profile named like the environment" aws_called "^aws\[qa\] s3 cp"

finished
check "DOWNLOAD=0 downloads nothing" env_down ENV=qa CONFIRM=qa DOWNLOAD=0
check "... (no file)" absent "$work/backups/$name"
check "... (the bucket is not read)" bash -c '! grep -q "s3 cp" "$1"' _ "$work/aws-calls"
check "... it still prints the name of the backup" contains "Backup: $name" "$work/log"
check "... and where it is" contains "s3://$bucket/backups/qa/$name" "$work/log"

finished 0000000000000000000000000000000000000000000000000000000000000000
check "a download that does not have the SHA-256 of the run fails" fails env_down ENV=qa CONFIRM=qa
check "... the file is removed" absent "$work/backups/$name"
check "... and its .sha256" absent "$work/backups/$name.sha256"
check "... saying that the backup is still in the bucket" contains "still in the bucket" "$work/log"
check "... and no success is reported" lacks "is shut down" "$work/log"

finished
printf '%s  %s\n' 1111111111111111111111111111111111111111111111111111111111111111 "$name" >"$work/s3/$bucket/backups/qa/$name.sha256"
check "a .sha256 that says another SHA-256 fails" fails env_down ENV=qa CONFIRM=qa
check "... the file is removed" absent "$work/backups/$name"

finished
rm "$work/s3/$bucket/backups/qa/$name"
check "a backup that cannot be downloaded fails" fails env_down ENV=qa CONFIRM=qa
check "... nothing is left behind" bash -c '[ -z "$(ls -A "$1")" ]' _ "$work/backups"

finished
echo 1 >"$work/run-status"
check "a shutdown that fails fails the command" fails env_down ENV=qa CONFIRM=qa
check "... with the address of the run" contains "https://github.com/yawar-uce/Yawar-Backend/actions/runs/101" "$work/log"
check "... nothing is downloaded" absent "$work/backups/$name"
check "... and no success is reported" lacks "is shut down" "$work/log"

finished
touch "$work/no-run"
check "a run that never appears fails" fails env_down ENV=qa CONFIRM=qa
check "... no run is followed" gh_not_called "run watch"

finished
sed -i '/Verified:/d' "$work/run-log"
check "a run whose log names no verified backup is not reported as a success" fails env_down ENV=qa CONFIRM=qa
check "... saying so" contains "names no verified backup" "$work/log"

finished
touch "$work/expired"
check "expired credentials stop the shutdown" fails env_down ENV=qa CONFIRM=qa
check "... with the message of the deployment" contains "The AWS credentials are expired." "$work/log"
check "... nothing is started" gh_not_called "workflow run"

finished
echo "$account_production" >"$work/variable"
check "the profile of another account stops the shutdown" fails env_down ENV=qa CONFIRM=qa
check "... nothing is started" gh_not_called "workflow run"

finished
check "a shutdown that is not confirmed starts nothing" fails env_down ENV=qa CONFIRM=production
check "... (nothing started)" gh_not_called "workflow run"
check "... saying so" contains "Not confirmed" "$work/log"
finished
check "without a terminal it needs CONFIRM" fails env_down ENV=qa
check "... (nothing started)" gh_not_called "workflow run"
check "... saying how" contains "CONFIRM=qa" "$work/log"
finished
check "it needs ENV: no environment is the default of a shutdown" fails env_down CONFIRM=qa
check "... (nothing started)" gh_not_called "workflow run"
finished
check "an unknown DOWNLOAD is refused" fails env_down ENV=qa CONFIRM=qa DOWNLOAD=yes
check "... (nothing started)" gh_not_called "workflow run"

# --- what the command may do
check "env-down.sh runs no terraform and no kubectl: the workflow does" bash -c '! grep -vE "^\s*#" "$1" | grep -qE "\b(terraform|kubectl)\b"' _ "$down"
check "make env-down runs it" bash -c 'grep -A2 "^env-down:" "$1" | grep -q "\.github/scripts/env-down\.sh"' _ "$root/build.mk"
check "ci.yml runs this test" contains ".github/scripts/test-env-commands.sh" "$root/.github/workflows/ci.yml"

if [ "$failures" -gt 0 ]; then
  echo "$failures check(s) failed"
  exit 1
fi
echo "all checks passed"
