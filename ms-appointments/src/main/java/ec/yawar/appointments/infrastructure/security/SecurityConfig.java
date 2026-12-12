package ec.yawar.appointments.infrastructure.security;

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
 * the one of the API Gateway (defence in depth); resource-ownership checks live in the use cases (T01). Each
 * feature adds its own matchers; everything else is denied.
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
                        // Donation points (YAW-238): anyone signed in reads; only recruitment and administrator write.
                        .requestMatchers(HttpMethod.GET, "/api/v1/donation-points", "/api/v1/donation-points/*")
                        .authenticated()
                        .requestMatchers(HttpMethod.POST, "/api/v1/donation-points")
                        .hasAnyRole("recruitment", "administrator")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/donation-points/*")
                        .hasAnyRole("recruitment", "administrator")
                        // Appointments (YAW-239): the donor's own; ownership is checked in the use cases (T01). Staff
                        // roles get nothing here except intake (below).
                        .requestMatchers(HttpMethod.POST, "/api/v1/appointments").hasRole("donor")
                        .requestMatchers(HttpMethod.GET, "/api/v1/appointments/me", "/api/v1/appointments/*")
                        .hasRole("donor")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/appointments/*").hasRole("donor")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/appointments/*").hasRole("donor")
                        // Intake (YAW-240): recruitment staff only, not even administrators; any appointment by id.
                        .requestMatchers(HttpMethod.POST, "/api/v1/appointments/*/donation").hasRole("recruitment")
                        // The intake list of a point and day (YAW-240); the donor's own list is /appointments/me.
                        .requestMatchers(HttpMethod.GET, "/api/v1/appointments").hasRole("recruitment")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
