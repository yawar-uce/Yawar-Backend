package ec.yawar.analytics.interfaces.openapi;

import io.swagger.v3.oas.annotations.OpenAPIDefinition;
import io.swagger.v3.oas.annotations.enums.SecuritySchemeType;
import io.swagger.v3.oas.annotations.info.Info;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.security.SecurityScheme;
import io.swagger.v3.oas.annotations.servers.Server;
import org.springframework.context.annotation.Configuration;

/**
 * OpenAPI 3 contract of ms-analytics (RNF-10), served at {@code /v3/api-docs}. The hand-written copy the frontend
 * works from is {@code docs/openapi/ms-analytics.yaml}; both describe the same paths, schemas and error codes.
 */
@Configuration(proxyBeanMethods = false)
@OpenAPIDefinition(
        info = @Info(title = "ms-analytics API", version = "0.1.0",
                description = "Indicators, units at risk of expiring, the forecast of the weekly demand and reports. "
                        + "Reached through the API Gateway. Errors produced by the API Gateway itself, before a "
                        + "request reaches this service, are `application/problem+json` with `type` `about:blank` "
                        + "(no error code, decide by status): 401 without a valid token, 403 without the role, 429 "
                        + "over the rate limit (with `Retry-After`), 503 when the service is unavailable and 504 "
                        + "when the call was cut after 2 s."),
        servers = @Server(url = "http://localhost:8000",
                description = "API Gateway (local; every environment uses its own host)"),
        security = @SecurityRequirement(name = "keycloak"))
@SecurityScheme(name = "keycloak", type = SecuritySchemeType.HTTP, scheme = "bearer", bearerFormat = "JWT",
        description = "Keycloak access token (Authorization Code + PKCE), audience yawar-api")
class OpenApiConfig {
}
