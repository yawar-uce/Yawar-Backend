# Runs without AWS: terraform test (mocked provider). Only plans: the resources of this root refuse to be destroyed,
# and a test that applies has to destroy what it created.
mock_provider "aws" {}

run "elastic_ip_of_the_node" {
  command = plan
  assert {
    condition     = keys(aws_eip.this) == ["public-0"] && aws_eip.this["public-0"].domain == "vpc"
    error_message = "qa keeps one Elastic IP: the one of the node"
  }
  assert {
    condition     = aws_eip.this["public-0"].tags["Name"] == "yawar-qa"
    error_message = "the ephemeral root finds the address by its Name tag, the one it has today"
  }
}

run "no_bastion_address" {
  command = plan
  assert {
    condition     = !contains(keys(aws_eip.this), "bastion")
    error_message = "the bastion Elastic IP exists only in production"
  }
}

run "ecr_repositories" {
  command = plan
  assert {
    condition     = length(aws_ecr_repository.this) == 11 && alltrue([for name in ["config-server", "discovery-service", "api-gateway", "ms-donors", "ms-appointments", "ms-inventory", "ms-distribution", "ms-cold-chain", "coldchain-simulator", "samba-ad", "web"] : contains(keys(aws_ecr_repository.this), name)])
    error_message = "the eleven repositories of ../../modules/yawar-k8s, by the same names"
  }
  assert {
    condition     = alltrue([for key, r in aws_ecr_repository.this : r.name == "yawar/${key}" && r.image_tag_mutability == "IMMUTABLE" && r.image_scanning_configuration[0].scan_on_push])
    error_message = "yawar/<name>, immutable tags and scan on push, as they are today"
  }
  assert {
    condition     = length(aws_ecr_lifecycle_policy.this) == 11 && alltrue([for key, p in aws_ecr_lifecycle_policy.this : p.repository == "yawar/${key}" && jsondecode(p.policy).rules[0].selection.countNumber == 20])
    error_message = "every repository keeps its last 20 images"
  }
}

run "nothing_is_imported_by_default" {
  command = plan
  assert {
    condition     = length(var.import_eip_allocation_ids) == 0 && length(var.import_ecr_repositories) == 0
    error_message = "a new account creates everything: the imports are only for the one-time migration"
  }
}

run "existing_resources_are_imported_from_variables" {
  command = plan
  # A mocked provider cannot import: the imported resources are overridden in this run, which is what terraform test
  # asks. The lifecycle policy is not imported: applying it over the one that exists overwrites it with the same rules.
  override_resource {
    target = aws_eip.this
  }
  override_resource {
    target = aws_ecr_repository.this
  }
  variables {
    import_eip_allocation_ids = { "public-0" = "eipalloc-0123456789abcdef0" }
    import_ecr_repositories   = ["ms-donors", "web"]
  }
  assert {
    condition     = keys(aws_eip.this) == ["public-0"] && length(aws_ecr_repository.this) == 11
    error_message = "importing adopts what exists; the set of resources is the same"
  }
}

run "an_import_of_an_unknown_address_is_refused" {
  command = plan
  variables {
    import_eip_allocation_ids = { "bastion" = "eipalloc-0123456789abcdef0" }
  }
  expect_failures = [var.import_eip_allocation_ids]
}

run "an_import_needs_an_allocation_id" {
  command = plan
  variables {
    import_eip_allocation_ids = { "public-0" = "203.0.113.10" }
  }
  expect_failures = [var.import_eip_allocation_ids]
}

run "a_repository_that_is_not_ours_is_not_imported" {
  command = plan
  variables {
    import_ecr_repositories = ["ms-unknown"]
  }
  assert {
    condition     = length(aws_ecr_repository.this) == 11 && !contains(keys(aws_ecr_repository.this), "ms-unknown")
    error_message = "the pipeline passes every repository yawar/* of the account: the ones this root does not declare are ignored"
  }
}
