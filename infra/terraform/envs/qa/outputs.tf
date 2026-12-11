output "public_ip" { value = module.cluster.public_ip }
output "public_url" { value = module.cluster.public_url }
output "control_plane_instance_id" { value = module.cluster.control_plane_instance_id }
output "node_instance_ids" { value = module.cluster.node_instance_ids }
output "bastion_public_ip" { value = module.cluster.bastion_public_ip }
output "ecr_registry" { value = module.cluster.ecr_registry }
output "downloads_bucket" { value = module.cluster.downloads_bucket }
output "public_ips" { value = join(" ", module.cluster.public_ips) }
