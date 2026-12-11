# shellcheck shell=bash
# Shared by the scripts that run on the control-plane node (sourced from the repository checkout).
export KUBECONFIG=${KUBECONFIG:-/etc/kubernetes/admin.conf}
export PATH=$PATH:/snap/bin # the AWS CLI; SSM may not include it
NS=yawar-$ENVIRONMENT

# Value of <key> of the Kubernetes Secret <name>; never printed by the callers.
secret() { kubectl -n "$NS" get secret "$1" -o "go-template={{index .data \"$2\" | base64decode}}"; }

# RDS mode is sticky (ADR-050). A release that already runs on RDS (Service "postgres" of type ExternalName) must not be
# deployed in a form that renders the in-cluster PostgreSQL again: it would start on an empty volume and the services would
# silently leave the data in RDS. Also, an RDS endpoint without a master login would fail late, inside a Helm hook.
# Env: RDS_ADDRESS, RDS_MASTER_SECRET_ARN, RDS_MASTER_PASSWORD_PARAMETER, RDS_MASTER_USERNAME,
#      RDS_ALLOW_LEAVE_RDS=yes (explicit override: go back to the in-cluster PostgreSQL on purpose, after a make db-backup)
rds_deploy_guard() {
  local type host
  type=$(kubectl -n "$NS" get service postgres --ignore-not-found -o 'jsonpath={.spec.type}')
  if [ "$type" = ExternalName ] && [ -z "${RDS_ADDRESS:-}" ] && [ "${RDS_ALLOW_LEAVE_RDS:-}" != yes ]; then
    host=$(kubectl -n "$NS" get service postgres -o 'jsonpath={.spec.externalName}')
    {
      echo "Refusing to deploy: $NS already runs on RDS (Service postgres is an ExternalName to $host),"
      echo "but RDS_ADDRESS is empty, so this deployment would render the in-cluster PostgreSQL on an empty volume."
      echo "Turn rds_enabled on again in Terraform (output rds_address), or, to leave RDS on purpose after a"
      echo "make db-backup, set RDS_ALLOW_LEAVE_RDS=yes."
    } >&2
    return 1
  fi
  if [ -n "${RDS_ADDRESS:-}" ]; then
    if [ -z "${RDS_MASTER_SECRET_ARN:-}" ] && [ -z "${RDS_MASTER_PASSWORD_PARAMETER:-}" ]; then
      echo "RDS_ADDRESS is set but neither RDS_MASTER_SECRET_ARN nor RDS_MASTER_PASSWORD_PARAMETER is: the job that creates the databases could not log in. Nothing was changed." >&2
      return 1
    fi
    if [ -z "${RDS_MASTER_SECRET_ARN:-}" ] && [ -z "${RDS_MASTER_USERNAME:-}" ]; then
      echo "RDS_MASTER_PASSWORD_PARAMETER needs RDS_MASTER_USERNAME. Nothing was changed." >&2
      return 1
    fi
  fi
}
