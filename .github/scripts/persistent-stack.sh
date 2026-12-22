#!/usr/bin/env bash
# The persistent Terraform root of an environment (infra/terraform/envs/<env>-persistent, YAW-350) owns what survives
# "terraform destroy" of the environment: the Elastic IPs and the ECR repositories. deploy.yml applies it first.
#
#   persistent-stack.sh imports <qa|production>
#       Finds what already exists in the account and prints the import variables of that root, one NAME=<json> per
#       line: the Elastic IPs by their Name tags (TF_VAR_import_eip_allocation_ids) and the repositories yawar/* by name
#       (TF_VAR_import_ecr_repositories). Importing what the state already holds does nothing, so this runs on every
#       deployment; what is not found is created. Two addresses with the same Name tag stop it: Terraform could not
#       tell which one is the address of the environment. A variable that is already set is passed as given (override).
#       It only reads.
#   persistent-stack.sh require-state <qa|production> <state bucket>
#       Fails unless that root has a state: the root of the environment no longer owns those resources, so it must
#       never be applied first.
#
# Env: the AWS credentials and region.
set -euo pipefail

usage() { echo "usage: $0 imports <qa|production> | require-state <qa|production> <state bucket>" >&2; exit 2; }
fail() { echo "::error::$*" >&2; exit 1; }

command=${1:-}
env=${2:-}
case $env in qa | production) ;; *) usage ;; esac

# "<key> <Name tag>" of every Elastic IP of the environment: local.elastic_ips of the persistent root.
elastic_ips() {
  case $env in
    qa) echo "public-0 yawar-qa" ;;
    production) printf '%s\n' "public-0 yawar-production" "public-1 yawar-production-nlb-1" "bastion yawar-production-bastion" ;;
  esac
}

eip_imports() {
  local key name ids count json="" sep=""
  while read -r key name; do
    ids=$(aws ec2 describe-addresses --filters "Name=tag:Name,Values=$name" --query 'Addresses[].AllocationId' --output text)
    read -r -a found <<<"$ids"
    count=${#found[@]}
    [ "$count" -le 1 ] ||
      fail "$count Elastic IPs carry the Name tag $name (${found[*]}): the address of $env cannot be told apart. Remove the tag from the ones that are not in use (do not release the one the DNS points to) and deploy again. Nothing was applied."
    [ "$count" -eq 1 ] || continue # none: Terraform creates it
    [[ ${found[0]} =~ ^eipalloc-[0-9a-f]+$ ]] || fail "Unexpected allocation id for the Name tag $name: ${found[0]}. Nothing was applied."
    json+="$sep\"$key\":\"${found[0]}\""
    sep=,
  done < <(elastic_ips)
  echo "{$json}"
}

ecr_imports() {
  local names name json="" sep=""
  names=$(aws ecr describe-repositories --query 'repositories[].repositoryName' --output text)
  while read -r name; do
    [[ $name =~ ^yawar/[a-z0-9][a-z0-9-]*$ ]] || continue # not ours
    json+="$sep\"${name#yawar/}\""
    sep=,
  done < <(tr '\t ' '\n\n' <<<"$names" | LC_ALL=C sort -u)
  echo "[$json]"
}

case $command in
  imports)
    [ $# -eq 2 ] || usage
    # Each value is computed before anything is printed: a refusal prints no variable.
    addresses=${TF_VAR_import_eip_allocation_ids:-}
    [ -n "$addresses" ] || addresses=$(eip_imports)
    repositories=${TF_VAR_import_ecr_repositories:-}
    [ -n "$repositories" ] || repositories=$(ecr_imports)
    echo "TF_VAR_import_eip_allocation_ids=$addresses"
    echo "TF_VAR_import_ecr_repositories=$repositories"
    ;;
  require-state)
    bucket=${3:-}
    [ $# -eq 3 ] && [ -n "$bucket" ] || usage
    key=yawar/$env-persistent/terraform.tfstate
    aws s3api head-object --bucket "$bucket" --key "$key" >/dev/null 2>&1 ||
      fail "The persistent Terraform root of $env has no state (s3://$bucket/$key). The root of the environment no longer owns the Elastic IPs or the ECR repositories (YAW-350): apply infra/terraform/envs/$env-persistent first, as deploy.yml does (docs/DEPLOYMENT.md, Persistent stack). Nothing was applied."
    ;;
  *) usage ;;
esac
