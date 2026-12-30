# api-gateway

API Gateway of Yawar (YAW-33): the only entry point of clients (web, mobile, AI agent). Spring Cloud Gateway on
WebFlux, Spring Boot 4.1, Spring Cloud 2025.1, Java 21, port **8000**. It validates the JWT, applies role-based
access and a per-user rate limit, protects each route with a circuit breaker, applies CORS and starts the trace.
It has no business logic and no dependency on `yawar-platform` (that library is servlet and JDBC based).
Every service still validates the JWT again and checks resource ownership (defence in depth, T01).

## Request flow
```
client -> Ingress (/api) -> CorrelationIdWebFilter -> CORS -> JWT + RBAC -> RequestRateLimiter -> CircuitBreaker
       -> lb://ms-donors (Eureka) -> service
```

| Path | Access | Goes to |
|---|---|---|
| `/api/v1/donors/**` | role `donor` | `lb://ms-donors`, path unchanged (no StripPrefix), `Authorization` forwarded unchanged |
| `GET /api/v1/donation-points`, `GET /api/v1/donation-points/{id}` | any valid token | `lb://ms-appointments`, same rules as ms-donors |
| `POST /api/v1/donation-points`, `PUT /api/v1/donation-points/{id}` | role `recruitment` or `administrator` | `lb://ms-appointments` |
| `POST /api/v1/appointments`, `GET /api/v1/appointments/me`, `GET`, `PUT`, `DELETE /api/v1/appointments/{id}` | role `donor` | `lb://ms-appointments` |
| `POST /api/v1/appointments/{id}/donation`, `GET /api/v1/appointments?pointId&date` | role `recruitment` only (not `administrator`) | `lb://ms-appointments` |
| `GET /api/v1/fridges`, `POST /api/v1/fridges`, `GET /api/v1/fridges/summary`, `GET /api/v1/fridges/{id}`, `GET /api/v1/fridges/{id}/readings`, `GET /api/v1/fridges/{id}/excursions` | role `logistics` only (a donor gets 403) | `lb://ms-cold-chain` (YAW-241, YAW-244, ADR-049) |
| `GET /api/v1/traceability/units`, `GET /api/v1/traceability/units/{unitId}` | roles `logistics`, `auditor`, `administrator` (the service leaves the donor out for logistics) | `lb://ms-traceability` (YAW-383, ADR-054) |
| `GET /api/v1/traceability/events`, `GET /api/v1/traceability/events/export`, `GET /api/v1/traceability/integrity` | roles `auditor`, `administrator` | `lb://ms-traceability` |
| `GET /api/v1/notifications`, `GET /api/v1/notifications/unread-count`, `POST /api/v1/notifications/{id}/read`, `POST /api/v1/notifications/read-all` | every role but `agent` (the service shows each one their own) | `lb://ms-notifications` (YAW-392, ADR-055) |
| `GET`, `PUT /api/v1/notifications/settings`, `POST /api/v1/notifications/telegram-links`, `DELETE /api/v1/notifications/telegram-link` | role `donor` | `lb://ms-notifications` |
| `GET`, `POST /api/v1/notifications/contact-requests` | role `administrator` | `lb://ms-notifications` (YAW-397) |
| `GET /ws` | public: the token goes in the first frame and the service checks it | `lb:ws://ms-notifications` (YAW-378) |
| `GET /api/v1/notifications/deliveries` | roles `auditor`, `administrator` | `lb://ms-notifications` |
| `POST /api/v1/notifications/campaigns/unsubscribe` | public: the code of the link is the proof, and the service limits the attempts per address (it needs `X-Forwarded-For`, which the gateway forwards) | `lb://ms-notifications` (YAW-410, YAW-412) |
| `GET /api/v1/campaigns`, `GET /api/v1/campaigns/templates`, `GET /api/v1/campaigns/{id}`, `GET /api/v1/campaigns/{id}/results` | roles `recruitment`, `administrator`, `auditor` (the service masks the small totals for the auditor) | `lb://ms-campaigns` (YAW-412) |
| `POST /api/v1/campaigns`, `PUT /api/v1/campaigns/{id}`, `POST /api/v1/campaigns/{id}/audience`, `/launch`, `/cancel`, `/close` | roles `recruitment`, `administrator` | `lb://ms-campaigns` |
| `GET /api/v1/analytics/dashboard`, `GET /api/v1/analytics/reports`, `GET /api/v1/analytics/models` | roles `recruitment`, `logistics`, `administrator`, `auditor` | `lb://ms-analytics` (YAW-423) |
| `GET /api/v1/analytics/expiry-risk` | roles `logistics`, `administrator`, `auditor` | `lb://ms-analytics` |
| `GET /api/v1/analytics/forecasts` | roles `recruitment`, `logistics`, `administrator`, `auditor`, `agent` | `lb://ms-analytics` |
| `POST /api/v1/analytics/models/train`, `GET /api/v1/analytics/models/runs/{id}` | role `administrator` | `lb://ms-analytics` |
| `/health/live`, `/health/ready`, `/info` | public | the gateway itself |
| every route | `X-Forwarded-For` reaches the service with one address: the caller as the gateway sees it (the last entry the proxy in front appended), never what the caller wrote | - |
| `/fallback/**` | nobody from outside | circuit breaker fallback (`forward:` does not pass through the security chain) |
| anything else | denied (401 without a token, 403 with one) | - |

Routes are in `application.yml` (`spring.cloud.gateway.server.webflux.routes`); a new service adds one route and
one `hasRole` line in `SecurityConfig`, plus a fallback mapping in `FallbackController`.

## Errors (RFC 7807, `application/problem+json`)
| Status | When | Headers |
|---|---|---|
| 401 | no token, malformed, bad signature, expired (30 s skew), wrong issuer or audience `yawar-api` | `WWW-Authenticate: Bearer` (no token) or `Bearer error="invalid_token"` |
| 403 | valid token without the role, or path not allowed | - |
| 429 | more than 60 requests/minute for the user | `X-RateLimit-Remaining`, `-Replenish-Rate`, `-Burst-Capacity`, `-Requested-Tokens`, `Retry-After` |
| 503 | ms-donors, ms-appointments or ms-cold-chain answered 502/503/504, or its circuit is open: nothing was done | `Retry-After: 30` only when the circuit is open |
| 504 | the service took over 2 s and the call was cut: it may still finish the work, so the outcome is unknown (repeat with the same `Idempotency-Key`) | none |
| 503 | the route's bulkhead is full (more calls in flight than its limit, see Bulkhead; the service is not at fault) | `Retry-After: 1` |

The body carries `status`, `title`, `detail`, `instance` and the `correlationId`. The reason a token failed is
never revealed. Every response, errors included, has an `X-Correlation-Id`.

## Rate limit (C-07) and its fallback
Token bucket in Redis: 1 token/s, burst 60 (60 requests per minute sustained) per key `user:<sub>` of the token.
Requests **without a bearer token** to `/api/**` are limited per IP (`ip:<address>`, same 60) by
`AnonymousRateLimitWebFilter`, which runs before Spring Security (the route filter runs after it, so it never sees
a 401). CORS preflights (`OPTIONS`) are exempt, and requests that carry a bearer header are limited per user once
authenticated; the cost of invalid tokens is bounded by the signature check and the throttled JWKS refresh below.
The address is the last `X-Forwarded-For` entry, which is the real client only if the Ingress is the one trusted proxy and
appends it (ingress-nginx `use-forwarded-headers` or the proxy protocol). Without an Ingress (docker compose) the header
is chosen by the client, so the per-IP limit can be spoofed there; it is meant for the cluster.
Spring's `RedisRateLimiter` is fail-open (on a Redis error it answers "allowed" with `X-RateLimit-Remaining: -1`);
`ResilientRateLimiter` detects that, a Redis error or a 500 ms timeout and decides with an in-memory Caffeine
bucket of the same size instead (YAW-DOC-07 §9.5). While Redis is down every pod counts on its own, so the effective
limit is up to `replicas x 60`. Redis is **not** part of readiness. Metric `yawar.gateway.ratelimit.fallback`.

## Circuit breaker
One instance per service (`ms-donors`, `ms-appointments`, `ms-cold-chain`, same limits): 20-call window, opens at 50 % failures, stays
open 30 s, 3 trial calls; time limit 2 s, connect timeout 1 s, response timeout 2 s. Only the responses 502/503/504
(`statusCodes: 502,503,504` of the route filter) and timeouts count as failures and get the fallback; a 500 of a
service is not a failure of the circuit and passes through with its own problem+json. The fallback is
`503 + Retry-After: 30` (no stale data: there is nothing safe to serve for donor profiles). No retry filter: POSTs
are not idempotent, and a retried request would be counted against the user's rate limit.
`Retry-After: 30` is sent only when the circuit is open.

### Bulkhead (calls in flight per route)
Spring Cloud CircuitBreaker wraps every route in a semaphore bulkhead and, unless it is configured, gives it the
Resilience4j default of **25 concurrent calls** (`enableSemaphoreDefaultBulkhead=false` does not remove it). With
that, 26 simultaneous requests were enough to get rejections, the rejections counted as failures of the service and the
circuit opened for 30 s for everybody (found by the k6 last-place test, YAW-48/239). `ResilienceConfig` now sets the
bulkhead explicitly:

| Property (`yawar.gateway.circuit-breaker.`) | Default | Meaning |
|---|---|---|
| `max-concurrent-calls` (env `GATEWAY_BULKHEAD_DEFAULT`) | 200 | default of every route without its own limit: the gateway's memory guard |
| `max-concurrent-calls-by-service.ms-donors` (env `GATEWAY_BULKHEAD_MS_DONORS`) | 50 | calls in flight to ms-donors before the next one is rejected |
| `max-concurrent-calls-by-service.ms-appointments` (env `GATEWAY_BULKHEAD_MS_APPOINTMENTS`) | 50 | the same for ms-appointments |
| `max-concurrent-calls-by-service.ms-cold-chain` | none (200) | ms-cold-chain (YAW-241) has no limit of its own yet and uses the default; add one when it has traffic to size it from |
| `bulkhead-max-wait` | 0s | must stay 0: a non-zero value stops the startup (see below) |
| `bulkhead-retry-after` | 1s | `Retry-After` of the rejection (whole seconds, at least 1) |

**All limits are per route and per gateway replica**, not shared: production runs 2 gateway replicas, so a service can
see up to twice the value in flight. The bulkhead has to shed load in the gateway, before the service, instead of
queueing the calls there. A service runs on virtual threads, takes a database connection from a Hikari pool of 10 and
waits at most 2 s for it, and the gateway's 2 s time limit ends every call. A call beyond the pool therefore only waits
for a connection, so the limit is sized from the pool, not from the gateway:

    limit = service replicas x Hikari pool x small factor = 2 x 10 x 2.5 = 50   (ms-donors and ms-appointments)

2 is the number of replicas of a service in production, 10 the Hikari pool (`maximum-pool-size`), 2.5 the factor: the
calls in flight may be two and a half times the connections available, because most calls hold a connection for a few
milliseconds, not the 2 s of the time limit. Across the 2 gateway replicas that is up to 100 calls toward 20
connections (an estimate, not a measurement under load). In qa (1 replica of the service, 10 connections) the
same 50 is five times the pool; set `GATEWAY_BULKHEAD_MS_DONORS` / `GATEWAY_BULKHEAD_MS_APPOINTMENTS` per environment
(for the Helm chart as `env` values of the `api-gateway` release; this chart does not set them yet, so the defaults
above apply) if a service or a pool changes. The 200 default is not a capacity figure: it only bounds the memory of
the gateway for a route nobody sized. Each route gets the default through `configureDefault`, so a route added later
(`ms-cold-chain`) never falls back to the library's 25; a name in `max-concurrent-calls-by-service` that is not a route
id stops the startup, and so does a non-zero `bulkhead-max-wait`: Resilience4j's reactive bulkhead blocks the Netty
event loop while it waits, so a full bulkhead must reject at once.

Every rejection increments the Micrometer counter `yawar.gateway.bulkhead.rejected{service}` (the route id), the same
way as `yawar.gateway.ratelimit.fallback` counts the limiter's fallbacks: alert on its rate, not on the circuit.
**The per-user rate limiter runs before the breaker and the bulkhead**, so a rejected attempt still consumes one token of
the user's 60 requests/minute; a client that gets the 503 should retry after `Retry-After` **with jitter** instead of in
a loop, or it exhausts its own quota and gets 429.

A call rejected by a full bulkhead says nothing about the service: `BulkheadFullException` is **ignored** by the circuit
breaker (neither failure nor success), so the circuit stays closed. The answer is `503` problem+json ("Too many requests
are being processed...") with `Retry-After: 1` and the `correlationId`. 503 and not 429 because 429 means "this user
used up their own 60 requests/minute" (`Retry-After` = refill time, the client must slow down), while here the route
is saturated by everybody and the next attempt may well fit: it is the same retry-soon semantics as the other 503
of the gateway, with a short `Retry-After` instead of the 30 s of an open circuit.

The Keycloak fallback is the JWKS cache (`ThrottledJwkSource`): tokens signed with a cached key keep validating while
Keycloak is down. The key set is refetched at most once per 30 s when a token names an unknown `kid` (Spring's
default would refetch per request, letting anyone hammer Keycloak) and once per 5 min; the fetch has a 1 s connect /
2 s response timeout.

## CORS
Origins come from `yawar.gateway.cors.allowed-origin-patterns` (env `CORS_ALLOWED_ORIGINS`, comma separated). The
same list says which pages may open the WebSocket `/ws`: the gateway answers 403 to the handshake of any other.
Defaults for dev: `http://localhost:5173`, `http://localhost:[*]`, `http://localhost`, `https://localhost`,
`capacitor://localhost`. qa and production set their own host in yawar-config. Credentials are off (bearer tokens,
no cookies); methods GET POST PUT PATCH DELETE OPTIONS; headers `Authorization`, `Content-Type`,
`Idempotency-Key`, `If-Match`, `If-None-Match`, `traceparent`, `tracestate`; exposed `ETag`, `Location`, `X-Correlation-Id`,
`X-RateLimit-Remaining`, `Retry-After`, `X-Data-Age`, `Content-Disposition`, `Date`; max age 3600 s. The gateway's headers win over any a service adds
(`DedupeResponseHeader`).

## Tracing
`CorrelationIdWebFilter` always generates a UUID `X-Correlation-Id` (a client cannot choose the id in our logs),
sends it to the service, returns it in the response and puts it in the MDC (JSON logs). Micrometer tracing sends
`traceparent` to the service and exports spans through OTLP. Known limit: a `traceparent` sent by a client is
continued, not discarded, so the gateway is not always the root of the trace; the correlation id is always ours.

## Configuration
| Variable | Meaning (default) |
|---|---|
| `GATEWAY_PORT` | `8000` |
| `KEYCLOAK_ISSUER_URI`, `KEYCLOAK_JWK_SET_URI` | issuer as the browser sees it / JWKS URL inside the cluster (same as ms-donors); audience `yawar-api` |
| `REDIS_HOST`, `REDIS_PORT`, `REDIS_PASSWORD` | rate limiter store (`localhost`, `6379`, empty) |
| `CORS_ALLOWED_ORIGINS` | see CORS |
| `EUREKA_HOST`, `EUREKA_PORT`, `EUREKA_USER`, `EUREKA_PASSWORD` | registry used by `lb://` |
| `CONFIG_SERVER_URL`, `CONFIG_SERVER_USER`, `CONFIG_SERVER_PASSWORD`, `CONFIG_IMPORT_MODE`, `CONFIG_FAIL_FAST` | config import (optional locally, required in Kubernetes) |
| `RABBITMQ_*` | Spring Cloud Bus (configuration refresh) only |
| `OTEL_EXPORTER_OTLP_ENDPOINT`, `TRACING_SAMPLING` | traces and metrics |

Tunables (in `application.yml`, overridable from yawar-config): `yawar.gateway.rate-limit.*`,
`yawar.gateway.circuit-breaker.*`.

## yawar-config
The repository `yawar-uce/yawar-config` is the source of the environment values; these are the proposed changes
(this module does not edit it).

`api-gateway.yml`:
```yaml
# api-gateway (Spring Cloud Gateway, YAW-33). Routes and security live in the service (application.yml and code).
server:
  port: ${GATEWAY_PORT:8000}
spring:
  data:
    redis:
      host: ${REDIS_HOST:localhost}
      port: ${REDIS_PORT:6379}
      password: ${REDIS_PASSWORD:}
  security:
    oauth2:
      resourceserver:
        jwt:
          issuer-uri: ${KEYCLOAK_ISSUER_URI:http://localhost:8080/realms/yawar-dev}
          jwk-set-uri: ${KEYCLOAK_JWK_SET_URI:http://localhost:8080/realms/yawar-dev/protocol/openid-connect/certs}
          audiences: yawar-api
management:
  endpoint:
    health:
      group:
        ready:
          include: readinessState         # Redis is not part of readiness (local rate limit fallback)
```
`application-qa.yml` and `application-production.yml` (they apply to every service; the property is only read by the
gateway). The public web host plus the local/app origins: `http://localhost:[*]` (desktop and dev servers),
`http://localhost` and `https://localhost` (Capacitor Android, whose scheme is configurable), `capacitor://localhost`
(Capacitor iOS):
```yaml
yawar:
  gateway:
    cors:
      allowed-origin-patterns:
        - https://<host>.sslip.io
        - http://localhost:[*]
        - http://localhost
        - https://localhost
        - capacitor://localhost
```
`application-dev.yml`: nothing (the defaults in the jar are the dev origins).
The jar already has the same defaults, so `api-gateway.yml` only makes them visible and tunable per environment
(the file in the repo today sets just the port); the CORS origins of qa and production are the one change that is
required. `application.yml` of yawar-config (RabbitMQ for Bus, Eureka, probes) applies to the gateway as is.

## Run and test
```bash
make up PROFILE=gateway               # config-server, discovery-service, api-gateway (+ the shared stack and Redis)
make up PROFILE=platform              # the above plus ms-donors
curl -i http://localhost:8000/api/v1/donors/me          # 401 problem+json without a token
cd api-gateway && ./mvnw verify       # standalone; tests need Docker (Redis container, pinned redis:8.2-alpine)
```
Unit tests (`*Test`): role converter, token validators, key resolver, local bucket, resilient limiter, problem
handlers, correlation filter. Integration tests (`*IT`, WireMock for the Keycloak JWKS and for ms-donors, real Redis
by Testcontainers): `JwtValidationIT`, `RbacIT`, `RateLimitIT`, `AnonymousRateLimitIT`, `RateLimitRedisDownIT`, `ServiceErrorPassThroughIT`, `CircuitBreakerIT`, `BulkheadFullIT`, `BulkheadDefaultIT`, `BulkheadLibraryDefaultControlIT`,
`SlowServiceIT`, `CorsIT`, `TracingIT`.
