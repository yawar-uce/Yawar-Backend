# The downloads bucket left Terraform (YAW-219): the service control policy of AWS Academy denies reading its Object
# Lock configuration. These blocks make Terraform forget it without deleting it; ../../bootstrap-downloads.sh keeps it.
removed {
  from = module.cluster.aws_s3_bucket.downloads
  lifecycle {
    destroy = false
  }
}

removed {
  from = module.cluster.aws_s3_bucket_public_access_block.downloads
  lifecycle {
    destroy = false
  }
}

removed {
  from = module.cluster.aws_s3_bucket_server_side_encryption_configuration.downloads
  lifecycle {
    destroy = false
  }
}

# The ECR repositories moved to ../qa-persistent (YAW-350): this root is destroyed between lab sessions and the images
# must stay. These blocks make this state forget them without deleting them; the persistent root imports them.
removed {
  from = module.cluster.aws_ecr_repository.this
  lifecycle {
    destroy = false
  }
}

removed {
  from = module.cluster.aws_ecr_lifecycle_policy.this
  lifecycle {
    destroy = false
  }
}

# The Elastic IP of the node moved to ../qa-persistent (YAW-350): the DNS records point to it. This state forgets it
# without releasing it; the module now finds it by its Name tag and only associates it.
removed {
  from = module.cluster.aws_eip.this
  lifecycle {
    destroy = false
  }
}
