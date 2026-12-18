# modules/edge-api

Amazon API Gateway **HTTP API** in front of the API Gateway (Spring Cloud Gateway), not instead of it (ADR-051,
YAW-252). Used by `envs/production` and `envs/qa` behind `edge_api_enabled` (default `false`: nothing is created and
the traffic path is the one of today). Nothing in this module was applied: check the AWS Academy limits of ADR-051 first.

```
client --> HTTP API (JWT authorizer, throttling, access log) --VPC Link--> NLB :443 --> ingress-nginx --> API Gateway
                                                      /ws, web app, /auth stay on the NLB host
```

| Resource | Notes |
|---|---|
| VPC Link v2 + security group | Network interfaces in the private subnets; the only egress is TCP 443 to the security group of the NLB. Needs the service-linked role `AWSServiceRoleForAPIGateway` |
| Authorizer `keycloak` | JWT, token from `Authorization`; issuer `<public url>/auth/realms/<realm>` and audience `yawar-api` are variables (realm `yawar-qa` / `yawar-production`) |
| Integration | `HTTP_PROXY`, any method, to the NLB listener 443, `server_name_to_verify` = public host; `integration_request_parameters` maps the Host header (the env roots set `overwrite:header.host` to the public host by default; `{}` if the Edge API refuses it, ADR-051 lab item 5) |
| Route `$default` | with the authorizer. The API Gateway denies every path it does not list (`/api/v1/**` all need a login), so **no public route**: `/health/*` and `/info` are probes and are not published |
| Route `OPTIONS /{proxy+}` | no authorizer: a CORS preflight carries no token. It is forwarded and answered by the API Gateway |
| CORS | none at the edge. The API Gateway owns it (one list of origins per environment); two lists would disagree |
| Stage `$default` | `auto_deploy`; throttling `throttling_rate_limit` (50 req/s, above 0) and `throttling_burst_limit` (100, at least 1): a flood guard that is **one budget shared by all clients** (an HTTP API has no per-client key; one heavy client can use all of it). The per-user limit stays in the API Gateway |
| Route settings `OPTIONS /{proxy+}` | its own, lower `preflight_throttling_rate_limit` (10) and `preflight_throttling_burst_limit` (20, validated not to exceed the stage): the route is unauthenticated, so anonymous traffic cannot spend the budget meant for signed-in users |
| Access log | CloudWatch Logs group `/aws/apigateway/<name>-edge`, retention `access_log_retention_days` (7). JSON: request id and time, source IP, method, route key, path, status, lengths and latencies, authorizer and integration errors. **Never** the Authorization header, token claims, bodies or the query string. **The source IP is personal data under the LOPDP**: for security and abuse analysis only, 7 days, not copied elsewhere; do not raise the retention without a stated purpose |

QA has no network load balancer, so enabling the layer there fails the plan with an explanation (precondition).

The Edge API protects nothing by itself while `/api` stays reachable on the NLB host, and its own 401 and 429 carry no
CORS headers: both are in ADR-051 (what closing the path requires, and the options for the browser).

## Outputs
`invoke_url` (the `execute-api` host: ACM is not available, so there is no custom domain), `api_id`, `vpc_link_id`,
`vpc_link_security_group_id`, `access_log_group`, and what the environment passed, for the root tests: `jwt_issuer`,
`upstream_host`, `integration_request_parameters`. The env roots republish `edge_api_url` and `edge_api_access_log_group`.

## Before pointing clients at it
The frontend `config.js` and the API Gateway CORS origins must include the `execute-api` host; `/ws`, Keycloak and the
web app keep using the NLB host. Costs: about 1 USD per million requests, CloudWatch Logs, no hourly charge for the
VPC Link. See ADR-051 for the list of checks.

## Test
`terraform -chdir=infra/terraform/modules/edge-api init -backend=false && terraform -chdir=... test` (mocked provider):
issuer and audience from the variables, default route authorized and only the preflight open, VPC Link in the given
subnets with egress only to the NLB group (and no inline rules on its security group), throttling of the stage and of the
preflight route with their validations, the Host mapping, log group and a log format without secrets, refusal without a
load balancer. The env root tests assert the issuer (`<public url>/auth/realms/yawar-production`), the upstream host and
the Host mapping that reach the module.
