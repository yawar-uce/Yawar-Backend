package ec.yawar.coldchain.infrastructure.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Resource server for Keycloak JWTs (issuer and audience {@code yawar-api} from configuration). RBAC here repeats
 * the one of the API Gateway (defence in depth); resource-ownership checks live in the use cases (T01). Fridges, their
 * readings and the dashboard are logistics data (ADR-049): only {@code logistics} reaches them, a donor gets 403. Everything else is denied.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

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
                        // The dashboard (YAW-244): the list, the summary, one fridge and (below) its excursions.
                        .requestMatchers(HttpMethod.GET, "/api/v1/fridges", "/api/v1/fridges/summary",
                                "/api/v1/fridges/*", "/api/v1/fridges/*/readings", "/api/v1/fridges/*/excursions")
                        .hasRole("logistics")
                        .requestMatchers(HttpMethod.POST, "/api/v1/fridges").hasRole("logistics")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
