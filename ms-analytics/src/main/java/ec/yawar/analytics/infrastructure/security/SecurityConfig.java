package ec.yawar.analytics.infrastructure.security;

import jakarta.servlet.DispatcherType;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;

/**
 * Resource server for Keycloak JWTs (issuer and audience {@code yawar-api} from configuration). Everything that is not
 * listed is denied: an endpoint is closed until it gets its line here.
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
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/dashboard")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor")
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/reports")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor")
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/expiry-risk")
                        .hasAnyRole("logistics", "administrator", "auditor")
                        .requestMatchers(HttpMethod.POST, "/api/v1/analytics/models/train").hasRole("administrator")
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/models/runs/*").hasRole("administrator")
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/forecasts")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor", "agent")
                        .requestMatchers(HttpMethod.GET, "/api/v1/analytics/models")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
