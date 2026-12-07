# QA (AWS Academy account A, YAW-219, YAW-228): the light tier. One t3.large with single-node Kubernetes in one public
# subnet of one zone; the node holds the Elastic IP. No load balancer, no bastion, no NAT. Every service still runs.
module "cluster" {
  source             = "../../modules/yawar-k8s"
  name               = "yawar-qa"
  vpc_cidr           = "10.0.0.0/16"
  availability_zones = 1
  node_count         = 1
  admin_cidr         = var.admin_cidr
  key_name           = var.key_name
  public_host        = var.public_host

  downloads_bucket = var.downloads_bucket
}
