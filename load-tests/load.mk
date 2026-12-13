##@ Load tests (YAW-48, need the running stack)

# Same pinned k6 locally and in CI. Host network: the tokens' issuer must stay http://localhost:<KEYCLOAK_PORT>.
K6_IMAGE ?= grafana/k6:2.4.0@sha256:d41bb79cd8de5a7ad619b53570e3712633e8bff0937010a5c6c57a4747e7a276

.PHONY: load-pull
load-pull: ## Download the pinned k6 image
	@docker pull -q $(K6_IMAGE)

# PROFILE=smoke (default) | gate | load | stress | rpm1k | rpm10k. The admin credentials reach k6 as environment variables, never as arguments.
.PHONY: load
load: export LOAD_PROFILE := $(PROFILE)
load: $(ENV_FILE) ## k6 load test of GET /donors/me through the gateway (PROFILE=smoke|gate|load|stress|rpm1k|rpm10k)
	@mkdir -p load-tests/results
	@set -a && . ./$(ENV_FILE) && set +a && \
	  PROFILE=$${LOAD_PROFILE:-smoke} \
	  GATEWAY_URL=$${GATEWAY_URL:-http://localhost:$${GATEWAY_PORT:-8000}} \
	  KEYCLOAK_URL=$${KEYCLOAK_URL:-http://localhost:$${KEYCLOAK_PORT:-8080}} \
	  docker run --rm --network host --user "$$(id -u):$$(id -g)" -v "$(CURDIR)/load-tests:/scripts" -w /scripts \
	    -e PROFILE -e REALM -e GATEWAY_URL -e KEYCLOAK_URL -e LOAD_ALLOW_REMOTE_KEYCLOAK \
	    -e KEYCLOAK_ADMIN_USER -e KEYCLOAK_ADMIN_PASSWORD \
	    $(K6_IMAGE) run --quiet donors-me.js

##@ Load tests of ms-appointments (YAW-239, need the running stack and the realm)

# SHORT=true is the smoke size (CI and quick local runs); VUS and DURATION change the size of a script (see the header
# of each one). BASE_URL (or GATEWAY_URL) is the gateway. Reports: load-tests/results/appointments-<name>.md and .json.
# Same pinned k6, host network and admin variables as `load`; setup creates the donors, teardown deletes them.
SHORT    ?=
VUS      ?=
DURATION ?=

define k6_appointments
	@mkdir -p load-tests/results
	@set -a && . ./$(ENV_FILE) && set +a && \
	  BASE_URL=$${BASE_URL:-$${GATEWAY_URL:-http://localhost:$${GATEWAY_PORT:-8000}}} \
	  KEYCLOAK_URL=$${KEYCLOAK_URL:-http://localhost:$${KEYCLOAK_PORT:-8080}} \
	  SHORT="$(SHORT)" VUS="$(VUS)" DURATION="$(DURATION)" \
	  docker run --rm --network host --user "$$(id -u):$$(id -g)" -v "$(CURDIR)/load-tests:/scripts" -w /scripts \
	    -e BASE_URL -e REALM -e KEYCLOAK_URL -e LOAD_ALLOW_REMOTE_KEYCLOAK -e SHORT -e VUS -e DURATION -e RACE_URL \
	    -e KEYCLOAK_ADMIN_USER -e KEYCLOAK_ADMIN_PASSWORD \
	    $(K6_IMAGE) run --quiet $(1)
endef

.PHONY: load-appointments
load-appointments: $(ENV_FILE) ## k6 load test of ms-appointments: 100 donors list points and slots, book and cancel (SHORT=true, VUS, DURATION)
	$(call k6_appointments,appointments-load.js)

.PHONY: load-appointments-stress
load-appointments-stress: $(ENV_FILE) ## k6 stress test of ms-appointments: donors raised in stages to 400, reports the breaking point (SHORT=true, VUS)
	$(call k6_appointments,appointments-stress.js)

.PHONY: load-appointments-spike
load-appointments-spike: $(ENV_FILE) ## k6 spike test of ms-appointments: 20 -> 300 donors -> 20, checks recovery (SHORT=true, VUS)
	$(call k6_appointments,appointments-spike.js)

.PHONY: load-appointments-last-place
load-appointments-last-place: $(ENV_FILE) ## k6 race for the last place of a slot: exactly one 201, the rest 409 or a bulkhead 503, no other 5xx (SHORT=true, VUS)
	$(call k6_appointments,appointments-last-place.js)

# Not a test: removes what a killed appointments run left (users, client, ACTIVE load-point-* points). Never run it while
# another appointments run uses the realm. Against qa: make load-appointments-clean ENV_FILE=deploy/local/qa.env
.PHONY: load-appointments-clean
load-appointments-clean: $(ENV_FILE) ## Delete the load-appt-* users, the temporary client and close the load-point-* points left by a killed run
	$(call k6_appointments,appointments-clean.js)
