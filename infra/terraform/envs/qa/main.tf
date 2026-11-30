# QA (AWS Academy account A, YAW-219): one t3.large with single-node Kubernetes.
module "cluster" {
  source     = "../../modules/yawar-k8s"
  name       = "yawar-qa"
  node_count = 1
  admin_cidr = var.admin_cidr
  key_name   = var.key_name

  downloads_bucket = var.downloads_bucket
}
