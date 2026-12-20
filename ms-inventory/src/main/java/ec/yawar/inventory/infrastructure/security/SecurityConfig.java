package ec.yawar.inventory.infrastructure.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Resource server for Keycloak JWTs (issuer and audience {@code yawar-api} from configuration). RBAC here repeats the
 * one of the API Gateway (defence in depth). The matrix, with the real realm roles:
 *
 * <pre>
 * GET   /api/v1/stock              hospital, logistics, administrator, auditor, agent   (aggregate only)
 * GET   /api/v1/stock/summary      logistics, administrator, auditor
 * GET   /api/v1/units, /units/{id} logistics, administrator, auditor
 * GET   /api/v1/units/{id}/history logistics, administrator, auditor
 * PATCH /api/v1/units/{id}/state   logistics
 * POST  /api/v1/units/{id}/release logistics
 * GET   /api/v1/thresholds         logistics, administrator, auditor
 * PUT   /api/v1/thresholds         administrator
 * </pre>
 *
 * A hospital sees the aggregated stock and nothing else; an auditor only reads; donors and recruitment get nothing.
 * Units are not resources of a person, so there is no ownership check here (T01 does not apply). Everything that is
 * not listed is denied.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    private static final String[] STAFF_READERS = {"logistics", "administrator", "auditor"};

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http) throws Exception {
        JwtAuthenticationConverter jwtConverter = new JwtAuthenticationConverter();
        jwtConverter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return http
                .authorizeHttpRequests(auth -> auth
                        // Error dispatches render the status of an already-authorized request (404, 400…).
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/health/live", "/health/ready", "/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        .requestMatchers(HttpMethod.GET, "/api/v1/stock")
                        .hasAnyRole("hospital", "logistics", "administrator", "auditor", "agent")
                        .requestMatchers(HttpMethod.GET, "/api/v1/stock/summary").hasAnyRole(STAFF_READERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/units", "/api/v1/units/*").hasAnyRole(STAFF_READERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/units/*/history").hasAnyRole(STAFF_READERS)
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/units/*/state").hasRole("logistics")
                        .requestMatchers(HttpMethod.POST, "/api/v1/units/*/release").hasRole("logistics")
                        .requestMatchers(HttpMethod.GET, "/api/v1/thresholds").hasAnyRole(STAFF_READERS)
                        .requestMatchers(HttpMethod.PUT, "/api/v1/thresholds").hasRole("administrator")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
