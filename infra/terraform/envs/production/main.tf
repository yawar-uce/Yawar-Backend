# Production (AWS Academy account B): three t3.large nodes, SSH through a bastion, nightly stop to save lab credit.
module "cluster" {
  source     = "../../modules/yawar-k8s"
  name       = "yawar-production"
  node_count = 3
  bastion    = true
  admin_cidr = var.admin_cidr
  key_name   = var.key_name

  downloads_bucket = var.downloads_bucket
}
