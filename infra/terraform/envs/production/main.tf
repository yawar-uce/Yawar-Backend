# Production (AWS Academy account B): three t3.large nodes, a network load balancer in front of the two workers and
# SSH through a bastion.
module "cluster" {
  source        = "../../modules/yawar-k8s"
  name          = "yawar-production"
  node_count    = 3
  bastion       = true
  load_balancer = true
  public_host   = var.public_host
  admin_cidr    = var.admin_cidr
  key_name      = var.key_name

  downloads_bucket = var.downloads_bucket
}
