# shellcheck shell=bash
# Shared by aws-secrets.sh and env-down.sh (YAW-365): which AWS profile of the PC belongs to an environment, and whether
# that profile is of the AWS account the environment expects. qa and production are two lab accounts: the credentials
# of one must never be written to, or used for, the other.

backend_repo=yawar-uce/Yawar-Backend

# Whether the credentials file or the config file of the PC has that profile. Only the section headers are read.
aws_has_profile() { # <name>
  local credentials=${AWS_SHARED_CREDENTIALS_FILE:-$HOME/.aws/credentials} config=${AWS_CONFIG_FILE:-$HOME/.aws/config}
  grep -qE "^\[$1\][[:space:]]*$" "$credentials" 2>/dev/null ||
    grep -qE "^\[profile $1\][[:space:]]*$" "$config" 2>/dev/null
}

# Sets and exports AWS_PROFILE: the one given; otherwise the profile named like the environment, if there is one;
# otherwise default.
aws_profile_for() { # <env>
  if [ -z "${AWS_PROFILE:-}" ]; then
    if aws_has_profile "$1"; then AWS_PROFILE=$1; else AWS_PROFILE=default; fi
  fi
  export AWS_PROFILE
}

# Sets account, the AWS account of the profile, and stops unless it is the one the environment expects: the variable
# AWS_ACCOUNT_ID of its GitHub environment. Without the variable (a first run) it prints the account and how to set the
# variable, and goes on: this script never sets it. A GitHub that cannot be asked is never taken as "no variable".
aws_account_check() { # <env> <what was not done, for the messages>
  local env=$1 nothing=$2 expected
  if ! account=$(aws sts get-caller-identity --query Account --output text 2>/dev/null); then
    echo "The AWS credentials are expired. Start the lab, copy the new ones (AWS Details) to the profile '$AWS_PROFILE' of ~/.aws/credentials and run this again. $nothing" >&2
    exit 1
  fi
  if ! expected=$(gh variable list --env "$env" --repo "$backend_repo" --json name,value \
    --jq '.[] | select(.name == "AWS_ACCOUNT_ID") | .value'); then
    echo "The variable AWS_ACCOUNT_ID of the GitHub environment '$env' could not be read (gh), so the account of the profile '$AWS_PROFILE' cannot be checked. $nothing" >&2
    exit 1
  fi
  if [ -z "$expected" ]; then
    echo "The profile '$AWS_PROFILE' is of the AWS account $account. The GitHub environment '$env' has no AWS_ACCOUNT_ID yet, so the account is not checked. To have it checked from now on:"
    echo "  gh variable set AWS_ACCOUNT_ID --env $env --repo $backend_repo --body $account"
  elif [ "$expected" != "$account" ]; then
    echo "The profile '$AWS_PROFILE' is of the AWS account $account, but the environment '$env' expects $expected (its variable AWS_ACCOUNT_ID). $nothing Use the profile of that account: AWS_PROFILE=<name>, or a profile named '$env' in ~/.aws/credentials." >&2
    exit 1
  else
    echo "AWS profile '$AWS_PROFILE': account $account, the one the environment '$env' expects."
  fi
}
