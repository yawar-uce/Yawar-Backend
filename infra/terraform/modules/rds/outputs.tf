output "address" {
  description = "Host name of the instance (resolves to a private address): the value of database.host in Helm."
  value       = aws_db_instance.this.address
}

output "port" {
  value = aws_db_instance.this.port
}

output "identifier" {
  value = aws_db_instance.this.identifier
}

output "master_username" {
  value = var.master_username
}

output "master_user_secret_arn" {
  description = "Secrets Manager secret (JSON username and password) created by RDS; null when manage_master_user_password is false."
  value       = try(aws_db_instance.this.master_user_secret[0].secret_arn, null)
}

output "master_password_parameter" {
  description = "SSM SecureString with the master password in the fallback mode; null when RDS manages it."
  value       = one(aws_ssm_parameter.master_password[*].name)
}

# What the environment really gets: the env roots republish them and their tests assert the safety settings reach the module.
output "multi_az" {
  value = aws_db_instance.this.multi_az
}

output "deletion_protection" {
  value = aws_db_instance.this.deletion_protection
}

output "skip_final_snapshot" {
  value = aws_db_instance.this.skip_final_snapshot
}

output "final_snapshot_identifier" {
  description = "Name of the snapshot taken when the instance is destroyed; null when skip_final_snapshot is true."
  value       = aws_db_instance.this.final_snapshot_identifier
}

output "backup_retention_period" {
  value = aws_db_instance.this.backup_retention_period
}

output "engine_major_version" {
  description = "PostgreSQL major version: the Helm chart tags the postgres client image of its Job with the same value."
  value       = var.engine_major_version
}

output "security_group_id" {
  value = aws_security_group.this.id
}

output "subnet_ids" {
  value = aws_subnet.data[*].id
}
