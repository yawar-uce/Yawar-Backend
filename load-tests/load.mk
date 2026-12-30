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

##@ Load tests of ms-inventory (need the stack with the compose profile inventory and the realm)

# Reads only (stock, summary, units, thresholds) as logistics users. It shares the temporary client and users of the
# cold-chain scripts: never run both at once on one realm; a killed run is cleaned with `make load-coldchain-clean`.
# Report: load-tests/results/inventory-load.md and .json.
.PHONY: load-inventory
load-inventory: $(ENV_FILE) ## k6 load test of the ms-inventory read API: 100 logistics users read stock, units and thresholds (SHORT=true, VUS, DURATION)
	$(call k6_appointments,inventory-load.js)

##@ Load tests of ms-distribution (need the stack with the compose profiles inventory and distribution, and the realm)

# Writes: hospital users create, read and cancel requests. It shares the temporary client and users of the cold-chain
# scripts, like load-inventory. Report: load-tests/results/distribution-load.md and .json.
.PHONY: load-distribution
load-distribution: $(ENV_FILE) ## k6 load test of the ms-distribution API: 50 hospital users create, read and cancel requests (SHORT=true, VUS, DURATION)
	$(call k6_appointments,distribution-load.js)

##@ Load tests of ms-traceability (need the stack with the compose profile traceability and the realm)

# Reads only, as auditors. It shares the temporary client and users of the cold-chain scripts, like load-inventory.
# Report: load-tests/results/traceability-load.md and .json.
.PHONY: load-traceability
load-traceability: $(ENV_FILE) ## k6 load test of the ms-traceability read API: 50 auditors read events, units and the hash chain (SHORT=true, VUS, DURATION)
	$(call k6_appointments,traceability-load.js)

##@ Load tests of ms-notifications (need the stack with the compose profile notifications and the realm)

# Reads the inbox and marks it as read, as logistics users; no message goes out. It shares the temporary client and users
# of the cold-chain scripts, like load-inventory. Report: load-tests/results/notifications-load.md and .json.
.PHONY: load-notifications
load-notifications: $(ENV_FILE) ## k6 load test of the ms-notifications API: 50 people read the bell and the inbox (SHORT=true, VUS, DURATION)
	$(call k6_appointments,notifications-load.js)

##@ Load tests of ms-campaigns (need the stack with the compose profile campaigns and the realm)

# Reads only, as recruitment users: no campaign is created or launched, so no invitation goes out. It shares the temporary
# client and users of the cold-chain scripts, like load-inventory. Report: load-tests/results/campaigns-load.md and .json.
.PHONY: load-campaigns
load-campaigns: $(ENV_FILE) ## k6 load test of the ms-campaigns read API: 50 people read the campaigns and the templates (SHORT=true, VUS, DURATION)
	$(call k6_appointments,campaigns-load.js)

##@ Load test of ms-analytics (YAW-423, needs the stack with the compose profile analytics and the realm)

# Reads only (dashboard, expiry risk, forecast, report) as logistics users. It shares the temporary client and users of the
# cold-chain scripts, like load-inventory. Report: load-tests/results/analytics-load.md and .json.
.PHONY: load-analytics
load-analytics: $(ENV_FILE) ## k6 load test of the ms-analytics read API: 100 people read the dashboard, the expiry risk, the forecast and a report (SHORT=true, VUS, DURATION)
	$(call k6_appointments,analytics-load.js)

##@ Load tests of ms-cold-chain (YAW-242, need the stack with the compose profile coldchain and the realm)

# Dashboard scripts (load, stress, spike) with the simulator publishing in the background, and the ingestion test. All go
# through load-tests/coldchain.sh (pinned k6, host network, admin variables as for the other scripts). SHORT=true is the smoke
# size; VUS, DURATION, FLEET (fridges), RATES (readings/s per fridge of each ingestion stage), STAGE_SECONDS and INGEST_SECONDS
# change the size (headers of the scripts). INGEST=false runs a dashboard script alone against any gateway (BASE_URL), as qa:
# the simulator reaches Mosquitto only inside the compose network or the cluster.
# Reports: load-tests/results/coldchain-<name>.md and .json. One cold-chain run at a time per realm: the client yawar-load-cc
# and the load-cc-* users have fixed names.
define coldchain
	@K6_IMAGE="$(K6_IMAGE)" COMPOSE="$(COMPOSE)" ENV_FILE="$(ENV_FILE)" SHORT="$(SHORT)" VUS="$(VUS)" DURATION="$(DURATION)" \
	  load-tests/coldchain.sh $(1)
endef

.PHONY: load-coldchain
load-coldchain: $(ENV_FILE) ## k6 load test of the ms-cold-chain dashboard: 100 users read it while the simulator ingests (SHORT=true, VUS, DURATION, INGEST=false)
	$(call coldchain,load)

.PHONY: load-coldchain-stress
load-coldchain-stress: $(ENV_FILE) ## k6 stress test of the ms-cold-chain dashboard: users raised in stages to 400, reports the breaking point (SHORT=true, VUS)
	$(call coldchain,stress)

.PHONY: load-coldchain-spike
load-coldchain-spike: $(ENV_FILE) ## k6 spike test of the ms-cold-chain dashboard: 20 -> 300 users -> 20, checks recovery (SHORT=true, VUS)
	$(call coldchain,spike)

.PHONY: load-coldchain-ingest
load-coldchain-ingest: $(ENV_FILE) ## Simulator-driven ingestion in stages (50 fridges x 2, 5, 10, 20 readings/s), then proves every reading was stored exactly once (SHORT=true)
	$(call coldchain,ingest)

# Not a test: removes what a killed cold-chain run left (client, load-cc-* users, simulator containers). Never run it while
# another cold-chain run uses the realm. Against qa: make load-coldchain-clean ENV_FILE=deploy/local/qa.env
.PHONY: load-coldchain-clean
load-coldchain-clean: $(ENV_FILE) ## Delete the load-cc-* users, the temporary client and the simulator containers left by a killed run
	$(call coldchain,clean)
