# QA (AWS Academy account A, YAW-219, YAW-228): the light tier. One t3.large with single-node Kubernetes in one public
# subnet of one zone; the node holds the Elastic IP and a t3.micro bastion is the only SSH entry (YAW-234). No load
# balancer, no NAT. Every service still runs.
module "cluster" {
  source             = "../../modules/yawar-k8s"
  name               = "yawar-qa"
  vpc_cidr           = "10.0.0.0/16"
  availability_zones = 1
  node_count         = 1
  service_nodes = [ # one node per microservice (YAW-219), one shared by two; the platform stays on the first node
    { name = "ms-donors", instance_type = "t3.medium" },
    { name = "ms-appointments", instance_type = "t3.medium" },
    { name = "ms-cold-chain", instance_type = "t3.large" }, # with TimescaleDB, Kafka, Mosquitto and the simulator
    # YAW-370: ms-inventory and ms-distribution share this node (qa only). A new node goes last: the private address of
    # a node is its position in this list, so the nodes above keep theirs.
    { name = "supply-chain", instance_type = "t3.medium" },
  ]
  bastion     = true
  admin_cidr  = var.admin_cidr
  key_name    = var.key_name
  public_host = var.public_host

  downloads_bucket = var.downloads_bucket
}
