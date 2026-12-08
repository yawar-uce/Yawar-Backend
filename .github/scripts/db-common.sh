# shellcheck shell=bash
# Shared by db-backup.sh and db-restore.sh (YAW-245): environment, lab account, node, bucket and passphrase.

repo_root=$(cd "$(dirname "${BASH_SOURCE[0]}")/../.." && pwd)

# Sets env, account, instance and bucket.
db_target() {
  env=${ENV:-}
  case $env in qa | production) ;; *) echo "ENV must be qa or production, not '$env'." >&2; exit 2 ;; esac
  export AWS_PROFILE=${AWS_PROFILE:-default}
  export AWS_REGION=${AWS_REGION:-us-east-1}
  export AWS_DEFAULT_REGION=$AWS_REGION
  if ! account=$(aws sts get-caller-identity --query Account --output text); then
    echo "The credentials of the AWS profile '$AWS_PROFILE' are invalid or expired: copy the new ones from the lab." >&2
    exit 1
  fi
  instance=$(aws ec2 describe-instances \
    --filters "Name=tag:Name,Values=yawar-$env-node-0" Name=instance-state-name,Values=running \
    --query 'Reservations[].Instances[].InstanceId' --output text)
  if [ -z "$instance" ] || [ "$instance" = None ]; then
    echo "No running node yawar-$env-node-0 in this account: start the lab (and the environment) first." >&2
    exit 1
  fi
  bucket=yawar-$env-downloads-$account
}

# Sets passphrase from BACKUP_PASSPHRASE or the keyboard (typed twice with "confirm"). Never stored.
db_passphrase() { # [confirm]
  passphrase=${BACKUP_PASSPHRASE:-}
  if [ -z "$passphrase" ]; then
    [ -t 0 ] || { echo "Set BACKUP_PASSPHRASE or run it in a terminal to type the passphrase." >&2; exit 2; }
    read -rsp "Passphrase of the backup: " passphrase
    echo >&2
    if [ "${1:-}" = confirm ]; then
      local again
      read -rsp "Type it again: " again
      echo >&2
      [ "$passphrase" = "$again" ] || { echo "The two passphrases differ." >&2; exit 2; }
    fi
  fi
  [ "${#passphrase}" -ge 12 ] || { echo "The passphrase must have at least 12 characters." >&2; exit 2; }
}

# Stores the passphrase in an SSM SecureString that the node reads; sent in a file, never as an argument.
put_passphrase() { # <parameter>
  local file
  file=$(mktemp)
  chmod 600 "$file"
  VALUE=$passphrase python3 -I -c 'import json, os, sys
print(json.dumps({"Name": sys.argv[1], "Type": "SecureString", "Overwrite": True, "Value": os.environ["VALUE"]}))' "$1" >"$file"
  aws ssm put-parameter --cli-input-json "file://$file" >/dev/null || { rm -f "$file"; return 1; }
  rm -f "$file"
}

# The bucket is versioned: every version of the object is removed, not only hidden.
remove_object() { # <bucket> <key>
  local versions version
  versions=$(aws s3api list-object-versions --bucket "$1" --prefix "$2" \
    --query '[Versions, DeleteMarkers][][].VersionId' --output text) || return 1
  for version in $versions; do
    [ "$version" = None ] || aws s3api delete-object --bucket "$1" --key "$2" --version-id "$version" >/dev/null
  done
}
