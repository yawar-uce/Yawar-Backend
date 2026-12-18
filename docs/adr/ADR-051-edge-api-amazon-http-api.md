# ADR-051: Edge API in front of the API Gateway using an Amazon API Gateway HTTP API and a VPC Link

- Status: Proposed
- Date: 2026-12-11
- Related: Jira YAW-252; ADR-045, ADR-050; T01; LOPDP; CLAUDE.md "Decisions after the documentation"

## Context
Names. **API Gateway** is the Spring Cloud Gateway module `api-gateway` (ADR-045), the only gateway the
documentation knows. **Edge API** is the Amazon API Gateway HTTP API of this ADR. The AWS product name is written out only in the title, in
this paragraph and in lab item 2 (where it is the name in the lab service list); everywhere else the documents say
"Edge API" or "HTTP API", so that "API Gateway" keeps meaning the Spring module. This is a decision after the
documentation.

Today every request reaches the network load balancer (NLB) of production, then ingress-nginx and the API Gateway.
Nothing in front of the cluster rejects a forged or expired token, absorbs a flood of requests or keeps an AWS-side
access log. An HTTP API is available in AWS Academy accounts (to be verified, see below) and costs per request, not
per hour. QA has no NLB (one node holding the Elastic IP, ADR-050), so the Edge API cannot front it until QA gets one.

## Decision
The Edge API sits **in front of** the API Gateway; it does not replace it. It is built by the Terraform module
`modules/edge-api` and turned on by one variable per environment, **`edge_api_enabled`** (default `false` in both
`envs/qa` and `envs/production`). With `false` no resource exists and the traffic path is the one of today.

| Layer | Responsibility |
|---|---|
| Edge API | VPC Link v2 to the NLB listener 443; JWT authorizer (Keycloak issuer + audience `yawar-api`); general throttling of the stage; access logs to CloudWatch; default route `$default` |
| API Gateway | Realm-role RBAC per path; per-user rate limit (Redis, 60/min); circuit breakers with fallback; `X-Correlation-Id` and `traceparent`; `lb://` routing through Eureka; CORS |
| Each service | Validates the token again; resource-ownership checks (T01) |

Why both. An HTTP API cannot do Eureka `lb://` routing, realm-role RBAC from Keycloak's `realm_access.roles`, the
Redis per-user limit or Resilience4j circuit breakers, and the tokens must be validated again by the services anyway.
The Edge API removes load before the cluster; the API Gateway keeps the rules that need the domain.

**Routes.** Two routes to the same VPC Link integration (`HTTP_PROXY`, `ANY`, TLS to the NLB listener 443 with
`server_name_to_verify` = the public host):
1. `$default` with the JWT authorizer. The API Gateway denies every path it does not list (SecurityConfig, ADR-045),
   so no path of the API is public at the edge: `/health/*` and `/info` are the Kubernetes probes and are not
   published here.
2. `OPTIONS /{proxy+}` **without** an authorizer. A browser CORS preflight carries no `Authorization` header; the
   authorizer would answer 401 and the web app would break. The preflight is forwarded and answered by the API
   Gateway.

**CORS stays in the API Gateway** (ADR-045 item 4: one list of origins per environment, in `yawar-config`). The Edge
API has no CORS configuration, otherwise the list would exist in two places and the two layers would disagree.

**JWT authorizer.** Identity source `$request.header.Authorization`; issuer `https://<public host>/auth/realms/<realm>`
with the realm `yawar-qa` or `yawar-production` (the same value the services use as `KEYCLOAK_ISSUER_URI`); audience
`yawar-api`. Both are variables of the module. API Gateway reads
`<issuer>/.well-known/openid-configuration` over the internet, so Keycloak must stay published on the NLB host with a
certificate that a public client trusts (Let's Encrypt works).

**Throttling.** Stage default route settings, variables `throttling_rate_limit` (default 50 requests/s, above 0)
and `throttling_burst_limit` (default 100, at least 1): a flood guard for the whole API, not a per-user rule. The numbers
are one budget shared by **all clients**: an HTTP API has no per-client throttling key, so one heavy client can use the
budget of everybody. The per-user limit stays in the API Gateway. The route `OPTIONS /{proxy+}` has no authorizer, so
anyone can send preflights; it gets its own, lower `route_settings` (variables `preflight_throttling_rate_limit`,
default 10, and `preflight_throttling_burst_limit`, default 20) so that unauthenticated traffic cannot spend the budget
meant for signed-in users. Lab item: check in the first apply how AWS accounts the stage default against the route
limits.

**Access logs.** JSON to a CloudWatch Logs group with retention (default 7 days): request id, time, source IP, method,
route key, path **without the query string**, status, response length, integration and response latencies, authorizer
and integration error messages. The format has no `Authorization` header, no token claims, no request or response
body and no query string. **The source IP is personal data under the LOPDP** (together with the time and the path it
identifies a person). It is kept for security and abuse analysis only, for the 7-day retention of the log group, and is
not copied elsewhere; a longer retention needs a stated purpose first (module variable `access_log_retention_days`).

**What stays on the NLB host.** `/ws` (an HTTP API cannot carry WebSocket connections), the web app `/`, Keycloak `/auth`, n8n and Grafana, and the ACME challenge of cert-manager. `/api` also stays
reachable on the NLB host while the Edge API is optional, so **the Edge API protects nothing by itself**: a client that
talks to the NLB host skips the authorizer, the throttling and the access log. Closing that path needs all of: (1) the
`/api` Ingress of ingress-nginx accepts only the VPC Link subnets (an allow-list on the address that ingress-nginx sees
through the PROXY protocol, which for Edge traffic is the VPC Link network interface); (2) the web app `config.js` and
the API Gateway CORS origins point to the `execute-api` host, with `/ws`, Keycloak and the web app staying on the NLB
host; (3) every other client of `/api` (smoke tests, load tests, the AI agent, demos) moves to the Edge URL or runs
inside the VPC; (4) the lab checks below pass. Until then the layer is **additive**: throttling, access logs and a JWT
pre-check for the clients that use it, not a gate.

**To verify in AWS Academy before any apply** (none was applied):
1. The VPC Link v2 needs the service-linked role `AWSServiceRoleForAPIGateway`; LabRole may not be allowed to create
   it (`iam:CreateServiceLinkedRole`). If the role does not exist in the account and cannot be created, the layer
   cannot be used.
2. Amazon API Gateway (HTTP APIs, `apigatewayv2:*`) is in the Learner Lab service list of both accounts.
3. A custom domain needs ACM, which AWS Academy does not offer, so clients use the `execute-api` URL. The frontend
   `config.js` and the API Gateway CORS origins then change; sslip.io cannot have an ACM-validated certificate.
4. Access logs: CloudWatch Logs needs a resource policy that lets `delivery.logs.amazonaws.com` write; the lab role may
   lack `logs:PutResourcePolicy`. The stage references the log group ARN, so a missing permission fails the apply.
5. The Host header the NLB target receives must match the ingress rule (`Host` is the public host). The environment
   roots therefore pass `integration_request_parameters = { "overwrite:header.host" = <public host> }` by default. The
   Edge API may refuse to override `Host`; if it does, the apply or the first request fails, and the fallback is a
   host-less Ingress rule for `/api` (the module variable can be set to `{}`).
6. Client IP. The entry of `X-Forwarded-For` to trust is the one the Edge API appended, the **second from the right**,
   and only when the peer (the rightmost address, ingress-nginx) is in the VPC Link subnets; any other entry is client
   input. But ingress-nginx with the PROXY protocol replaces the header with the address it sees, so today the Spring
   API Gateway sees the VPC Link network interface for all Edge traffic, and its anonymous per-IP limit (requests
   without a token) collapses into one bucket for that traffic. Lab item and follow-up: configure ingress-nginx to keep
   the forwarded chain (`use-forwarded-headers` with `compute-full-forwarded-for` and `proxy-real-ip-cidr` limited to the
   VPC Link subnets) and teach the API Gateway to read the second entry from the right in that case.
7. Errors that the Edge API itself generates (401 from the authorizer, 429 from throttling, 5xx of the integration)
   carry **no CORS headers**, so a browser on another origin cannot read them: the web app sees an opaque network
   error, not a 401. Options for the lab, to decide once the web app uses the `execute-api` host: (a) edge CORS
   restricted to the same list of origins as the API Gateway (a second copy of the list, kept in sync by the same
   variable); (b) the web app treats an opaque failure of a call that carries a token as "refresh the token once, then
   back off". Not enabled now: edge CORS stays off (see above).
8. Limits: 30 s integration timeout (fine, long operations are 202 + WebSocket), 10 MB payload.
9. The NLB exists only in production (`load_balancer = true`). Enabling the layer in QA fails a module precondition
   with an explanation.
10. Multi-AZ and other AWS Academy limits of RDS are in ADR-050 and do not affect this layer.

**Cost.** HTTP API requests (about 1 USD per million), CloudWatch Logs ingestion and storage, and the VPC Link v2 ENIs
(no hourly charge for the link itself; the ENIs live in the private subnets). No NAT Gateway is involved.

## Consequences
- (+) Forged or expired tokens and floods are stopped before the cluster; an AWS-side access log without secrets.
- (+) One variable removes the whole layer; the default plan does not change.
- (-) Two API hosts (execute-api and the NLB host); 10-30 ms of extra latency; CloudWatch cost.
- (-) JWT validation is duplicated by design; issuer and audience live in the Edge API and in the services.
- (-) Not usable in QA until QA has an NLB, and unverified in the lab until the points above are checked.
- (-) While `/api` stays reachable on the NLB host, the Edge API protects nothing by itself: it is additive (see "What
  stays on the NLB host" for what closing the path requires).
- (-) Edge-generated 401 and 429 are not readable by browsers (no CORS headers), and the per-IP limit of anonymous
  requests collapses for Edge traffic until ingress-nginx and the API Gateway handle the forwarded chain (lab items 6
  and 7).
- (-) The access log holds source IPs (personal data) for 7 days.

## Alternatives considered
- Replacing the API Gateway: Eureka `lb://`, realm-role RBAC and the Redis limiter are not possible in an HTTP API.
- A REST API with usage plans: higher cost and it needs an account-level CloudWatch role.
- An Application Load Balancer in front: the NLB with ingress-nginx already works and the ALB brings no token check.
- Edge CORS configuration: rejected, see above.
- A `public` mode (internet integration to the NLB host, usable without a VPC Link and in QA): it would work around
  the service-linked role problem but exposes a second public path and does not test the VPC Link; left out, it can
  be added later behind the same variable.

## References
ADR-045, ADR-050; T01; LOPDP; Jira YAW-252.
