##@ Terraform (AWS)

TF_DIRS := infra/terraform/modules/yawar-k8s infra/terraform/modules/rds infra/terraform/modules/edge-api infra/terraform/envs/qa infra/terraform/envs/production infra/terraform/envs/qa-persistent infra/terraform/envs/production-persistent

.PHONY: tf-check
tf-check: ## Format, validate and test the Terraform code with mocked AWS (no credentials, nothing is created)
	terraform fmt -check -recursive infra/terraform
	@set -e; for d in $(TF_DIRS); do echo "== $$d"; \
	  terraform -chdir=$$d init -backend=false -input=false >/dev/null; \
	  terraform -chdir=$$d validate; \
	  terraform -chdir=$$d test; \
	done
	REQUIRE_TERRAFORM=1 .github/scripts/test-terraform-stacks.sh
	cd infra/terraform/envs/production/lambda && python3 -B -m unittest -q test_stop_instances
