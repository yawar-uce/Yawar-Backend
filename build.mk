# Build and test targets (included by the Makefile). They run the Maven wrapper on the root aggregator pom.
# S=<folder> limits them to one module (e.g. S=ms-donors, S=yawar-platform): its dependencies are installed
# first without tests, then only that module's tests run. Without S every module is built and tested.
#
# Test layers (testing contract, every module follows the same naming):
#   *Test.java            unit tests          (surefire)   make test
#   *IT.java              integration tests   (failsafe)   make test-it
#   *AcceptanceIT.java    one per Gherkin scenario, through the API (hu01_sc1_…)   make acceptance
#   *ContractIT.java      API matches OpenAPI/AsyncAPI (V-02)                    make contract
# Each module's pom exposes the property skipUTs (surefire <skipTests>${skipUTs}</skipTests>) and runs JaCoCo
# with a 70 % line gate at verify (V-01).

MVN := ./mvnw -B -ntp

# Dependencies of S (e.g. yawar-platform for ms-donors) go to ~/.m2 first, without tests.
define mvn_scoped
	@if [ -n "$(S)" ]; then \
	  [ -f "$(S)/pom.xml" ] || { echo "No module '$(S)': use a top-level folder name (e.g. S=ms-donors)"; exit 2; }; \
	  $(MVN) -q -pl $(S) -am install -DskipTests -Djacoco.skip=true && \
	  $(MVN) -pl $(S) $(1); \
	else \
	  $(MVN) $(1); \
	fi
endef

IT_FLAGS := -DskipUTs=true -Djacoco.skip=true -Dit.failIfNoSpecifiedTests=false

##@ Build and test (S=<folder> for one module)

.PHONY: build
build: ## Compile and package without tests
	$(call mvn_scoped,package -DskipTests -Djacoco.skip=true)

.PHONY: test
test: ## Unit tests (JUnit 5 + Mockito + AssertJ)
	$(call mvn_scoped,test)

.PHONY: test-it
test-it: ## Integration tests with Testcontainers (Docker must be running)
	$(call mvn_scoped,verify $(IT_FLAGS) '-Dit.test=*IT$(,)!*AcceptanceIT$(,)!*ContractIT')

.PHONY: acceptance
acceptance: ## Functional/acceptance tests, one per Gherkin scenario
	$(call mvn_scoped,verify $(IT_FLAGS) '-Dit.test=*AcceptanceIT')

.PHONY: contract
contract: ## Contract tests against OpenAPI/AsyncAPI (V-02); CONTRACT_UPDATE=true rewrites docs/openapi/<ms>.yaml
	$(call mvn_scoped,verify $(IT_FLAGS) '-Dit.test=*ContractIT' $(if $(CONTRACT_UPDATE),-Dcontract.update=true))

.PHONY: coverage
coverage: ## All tests + JaCoCo gate; prints line coverage and the HTML report path per module
	@rc=0; $(MAKE) --no-print-directory _verify S=$(S) || rc=$$?; \
	for csv in $(if $(S),$(S),*)/target/site/jacoco/jacoco.csv; do \
	  [ -f "$$csv" ] || continue; \
	  mod=$${csv%%/*}; \
	  awk -F, -v m="$$mod" 'NR>1 {miss+=$$8; cov+=$$9} END {if (miss+cov>0) printf "%-20s line coverage %5.1f %%  ->  %s/target/site/jacoco/index.html\n", m, 100*cov/(miss+cov), m}' "$$csv"; \
	done; exit $$rc

.PHONY: _verify
_verify:
	$(call mvn_scoped,verify)

##@ CD (YAW-16)

# ENV=qa|production (default qa) is the GitHub environment; AWS_PROFILE the lab credentials (without it: the profile
# named like ENV if the PC has one, otherwise "default"). Both commands check the AWS account of the profile first.
.PHONY: aws-secrets
aws-secrets: ## Copy the AWS lab credentials to the GitHub environment ENV and deploy it (DEPLOY=0: credentials only; DATA=backup|seed: the data of a new cluster, seed only in qa)
	@.github/scripts/aws-secrets.sh

.PHONY: env-down
env-down: ## Shut ENV down between lab sessions: verified backup, then its nodes and cluster are destroyed; the backup is downloaded to backups/ (DOWNLOAD=0: not downloaded)
	@ENV=$(ENV) .github/scripts/env-down.sh

.PHONY: quiesce-test
quiesce-test: ## The drain before a shutdown against a real RabbitMQ and a real Kafka (Docker)
	@bash deploy/aws/quiesce-brokers-test.sh

.PHONY: db-backup
db-backup: ## Download an encrypted backup of the ENV databases to backups/ (asks for a passphrase); STORE=bucket keeps it in the bucket
	@ENV=$(ENV) DB_MODE=$(DB_MODE) STORE=$(STORE) .github/scripts/db-backup.sh

.PHONY: db-restore
db-restore: ## REPLACE the ENV databases with the backup FILE=backups/<file> (FILE=latest: the latest kept in the bucket)
	@ENV=$(ENV) FILE=$(FILE) DB_MODE=$(DB_MODE) RESET_STAFF_ACCOUNTS=$(RESET_STAFF_ACCOUNTS) .github/scripts/db-restore.sh

.PHONY: blood-key-export
blood-key-export: ## Copy the blood type key of the ENV cluster into its GitHub secret (once)
	@ENV=$(ENV) .github/scripts/blood-key.sh export

.PHONY: blood-key-new
blood-key-new: ## Generate a blood type key for an ENV without data and store it in GitHub
	@ENV=$(ENV) .github/scripts/blood-key.sh new

##@ Promotion to production, one part per microservice (YAW-29, docs/BRANCHING.md)

.PHONY: release-part
release-part: ## Local branch release/production-<PART> (a number of make release-parts): origin/production plus that part's files from origin/qa
	@.github/scripts/release-parts.sh create "$(PART)"

.PHONY: release-update
release-update: ## On release/production-<PART>: stage what makes it part <PART> of the current plan after qa changed (one more commit)
	@.github/scripts/release-parts.sh update "$(PART)"

.PHONY: release-parts
release-parts: ## The parts still to send with their number of files, what each deploys and its contents (origin/qa against origin/production)
	@git fetch -q origin qa production
	@.github/scripts/release-parts.sh count

##@ End-to-end tests (YAW-47, need the running stack)

# Runs e2e-tests/ against the stack of `make up PROFILE=platform` + `make keycloak-import`. The Keycloak admin
# credentials and ports come from deploy/local/.env (GATEWAY_URL / KEYCLOAK_URL / REALM override the defaults).
# E2E_TESTS selects classes (failsafe's -Dit.test), e.g. make e2e E2E_TESTS='ColdChain*E2E' for the cold chain alone.
E2E_TESTS ?=
.PHONY: e2e
e2e: $(ENV_FILE) ## API-level E2E tests through the API Gateway (stack up and realm imported; E2E_TESTS='ColdChain*E2E' selects classes; see e2e-tests/README.md)
	@set -a && . ./$(ENV_FILE) && set +a && \
	  GATEWAY_URL=$${GATEWAY_URL:-http://localhost:$${GATEWAY_PORT:-8000}} \
	  KEYCLOAK_URL=$${KEYCLOAK_URL:-http://localhost:$${KEYCLOAK_PORT:-8080}} \
	  $(MVN) -f e2e-tests/pom.xml verify $(if $(E2E_TESTS),-Dit.test='$(E2E_TESTS)')
