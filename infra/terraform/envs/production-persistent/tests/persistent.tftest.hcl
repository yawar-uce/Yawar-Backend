# Runs without AWS: terraform test (mocked provider). Only plans: the resources of this root refuse to be destroyed,
# and a test that applies has to destroy what it created.
mock_provider "aws" {}

run "elastic_ips_of_the_load_balancer" {
  command = plan
  assert {
    condition     = toset(keys(aws_eip.this)) == toset(["public-0", "public-1", "bastion"]) && alltrue([for a in aws_eip.this : a.domain == "vpc"])
    error_message = "production keeps one Elastic IP per load balancer zone and the one of the bastion"
  }
  assert {
    condition     = aws_eip.this["public-0"].tags["Name"] == "yawar-production" && aws_eip.this["public-1"].tags["Name"] == "yawar-production-nlb-1"
    error_message = "the ephemeral root finds the addresses by their Name tags, the ones they have today"
  }
}

run "bastion_address" {
  command = plan
  assert {
    condition     = aws_eip.this["bastion"].tags["Name"] == "yawar-production-bastion"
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
    import_eip_allocation_ids = { "public-0" = "eipalloc-0123456789abcdef0", "public-1" = "eipalloc-0123456789abcdef1" }
    import_ecr_repositories   = ["ms-donors", "web"]
  }
  assert {
    condition     = length(aws_eip.this) == 3 && length(aws_ecr_repository.this) == 11
    error_message = "importing adopts what exists; the set of resources is the same"
  }
}

run "the_bastion_address_is_adopted_once_it_exists" {
  command = plan
  override_resource {
    target = aws_eip.this
  }
  variables {
    import_eip_allocation_ids = { "public-0" = "eipalloc-0123456789abcdef0", "public-1" = "eipalloc-0123456789abcdef1", "bastion" = "eipalloc-0123456789abcdef2" }
  }
  assert {
    condition     = length(aws_eip.this) == 3
    error_message = "the pipeline looks every address up on every deployment: the one of the bastion too, after its first apply"
  }
}

run "an_import_of_an_unknown_address_is_refused" {
  command = plan
  variables {
    import_eip_allocation_ids = { "public-2" = "eipalloc-0123456789abcdef0" }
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
