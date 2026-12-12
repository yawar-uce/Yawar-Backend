package ec.yawar.donors.interfaces.openapi;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;
import org.springframework.context.annotation.Configuration;

/** OpenAPI 3 contract of ms-donors (RNF-10), served at {@code /v3/api-docs}. */
@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(
        info = @Info(title = "ms-donors API", version = "0.1.0",
                description = "Donor profile, consents (LOPDP) and eligibility. Reached through the API Gateway.\n\n"
                        + "Implemented: `GET` and `PUT /api/v1/donors/me` (If-Match), "
                        + "`POST /api/v1/donors/me/consents`, `GET /api/v1/donors/me/export` (data download), "
                        + "`DELETE /api/v1/donors/me` (account deletion) and the staff confirmation of the blood type. "
                        + "The donor's active consents are returned inside the profile.\n\n"
                        + "Errors produced by the API Gateway itself, before a request reaches this service, are "
                        + "`application/problem+json` with `type` `about:blank` (no error code, decide by status): 401 "
                        + "without a valid token, 403 without the role, 429 over the rate limit (with `Retry-After`), "
                        + "503 when the service is unavailable or the gateway sheds load (nothing was done; "
                        + "`Retry-After` only when the gateway knows how long to wait) and 504 when the call was cut "
                        + "after 2 s (the outcome is unknown: repeat with the same `Idempotency-Key`). "
                        + "The service itself can answer any operation, as `application/problem+json` with these "
                        + "codes, 404 `not-found` (no such path), 405 `method-not-allowed`, 415 "
                        + "`unsupported-media-type` and 500 `internal-error` (an unexpected failure; the body "
                        + "says nothing about it)."),
        servers = @Server(url = "http://localhost:8000", description = "API Gateway (local; every environment uses its own host)"),
        security = @SecurityRequirement(name = "keycloak"))
@SecurityScheme(name = "keycloak", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT",
        description = "Keycloak access token (Authorization Code + PKCE), audience yawar-api")
class OpenApiConfig {
}
