#!/usr/bin/env bash
# Runs a script on the control-plane node through SSM RunCommand (no SSH from CI) and prints its output. The command and
# its environment are recorded by AWS: never pass a secret here (use an SSM SecureString parameter).
#
# Usage: ssm-run.sh <instance-id> <script> [NAME=value ...]      Env: TIMEOUT_S (1800), POLL_S (10)
set -euo pipefail

instance=${1:?usage: $0 <instance-id> <script> [NAME=value ...]}
script=${2:?script}
shift 2
timeout=${TIMEOUT_S:-1800}

params=$(mktemp)
trap 'rm -f "$params"' EXIT
python3 -I - "$script" "$timeout" "$@" >"$params" <<'PY'
import json, shlex, sys

script, timeout, pairs = sys.argv[1], sys.argv[2], sys.argv[3:]
lines = ["#!/usr/bin/env bash"]
for pair in pairs:
    name, value = pair.split("=", 1)
    lines.append(f"export {name}={shlex.quote(value)}")
body = open(script, encoding="utf-8").read().splitlines()
lines += body[1:] if body and body[0].startswith("#!") else body
# SSM runs the commands with sh: hand the script to bash.
wrapped = ["cat >/tmp/yawar-ssm.sh <<'YAWAR_SSM'", *lines, "YAWAR_SSM", "bash /tmp/yawar-ssm.sh"]
print(json.dumps({"commands": wrapped, "executionTimeout": [timeout]}))
PY

# The agent may still be starting (new or just started instance).
deadline=$((SECONDS + 900))
until [ "$(aws ssm describe-instance-information --filters "Key=InstanceIds,Values=$instance" \
  --query 'InstanceInformationList[0].PingStatus' --output text)" = Online ]; do
  [ "$SECONDS" -lt "$deadline" ] || { echo "::error::SSM agent of $instance is not online."; exit 1; }
  sleep "${POLL_S:-10}"
done

id=$(aws ssm send-command --instance-ids "$instance" --document-name AWS-RunShellScript \
  --comment "yawar $(basename "$script")" --parameters "file://$params" --query Command.CommandId --output text)
deadline=$((SECONDS + timeout + 120))
while :; do
  sleep "${POLL_S:-10}"
  status=$(aws ssm get-command-invocation --command-id "$id" --instance-id "$instance" --query Status --output text 2>/dev/null || echo Pending)
  case $status in
    Pending | InProgress | Delayed) [ "$SECONDS" -lt "$deadline" ] || { echo "::error::SSM command $id timed out."; exit 1; } ;;
    *) break ;;
  esac
done
# AWS returns at most the first 24 000 characters of each stream; the scripts keep their output short.
aws ssm get-command-invocation --command-id "$id" --instance-id "$instance" --query StandardOutputContent --output text
errors=$(aws ssm get-command-invocation --command-id "$id" --instance-id "$instance" --query StandardErrorContent --output text)
if [ -n "$errors" ] && [ "$errors" != None ]; then printf -- '--- stderr ---\n%s\n' "$errors"; fi
[ "$status" = Success ] || { echo "::error::$(basename "$script") ended on the node as $status."; exit 1; }
