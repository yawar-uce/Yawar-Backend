# Production (AWS Academy account B, YAW-29, YAW-228): the strong tier. Its own VPC (10.20.0.0/16) in two zones:
#   - public subnets: the network load balancer (the only way in for HTTP/HTTPS) and the bastion;
#   - private subnets: three t3.large Kubernetes nodes (control plane in the first zone, one worker per zone) with no
#     public address; they go out to the internet through the bastion, which is also the NAT instance.
module "cluster" {
  source             = "../../modules/yawar-k8s"
  name               = "yawar-production"
  vpc_cidr           = "10.20.0.0/16"
  availability_zones = 2
  private_nodes      = true
  node_count         = 3
  service_nodes = [ # one node per microservice (YAW-219); the platform stays on the first three nodes
    { name = "ms-donors", instance_type = "t3.medium" },
    { name = "ms-appointments", instance_type = "t3.medium" },
    { name = "ms-cold-chain", instance_type = "t3.large" }, # with TimescaleDB, Kafka and Mosquitto
  ]
  bastion       = true
  load_balancer = true
  # The Elastic IPs (load balancer zones and bastion) belong to ../production-persistent (YAW-350).
  bastion_elastic_ip = true
  public_host        = var.public_host
  admin_cidr         = var.admin_cidr
  key_name           = var.key_name

  downloads_bucket = var.downloads_bucket
}
