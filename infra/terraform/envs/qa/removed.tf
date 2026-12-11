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
