package ec.yawar.donors.infrastructure.security;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorityAuthorizationManager;
import org.springframework.security.authorization.AuthorizationManagers;
import jakarta.servlet.DispatcherType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.access.intercept.RequestAuthorizationContext;

/**
 * Resource server for Keycloak JWTs (issuer and audience {@code yawar-api} from configuration). RBAC here repeats
 * the gateway's (defence in depth); resource-ownership checks live in the use cases (T01).
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    /** Every role of the realm but donor. */
    private static final String[] STAFF = {"recruitment", "logistics", "hospital", "administrator", "auditor", "agent"};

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
                        .requestMatchers(HttpMethod.PUT, "/api/v1/donors/*/blood-type").hasRole("recruitment")
                        .requestMatchers(HttpMethod.GET, "/api/v1/donors/blood-type-corrections").hasRole("recruitment")
                        // Staff accounts (Active Directory) are never deleted, even if they are donors too (ADR-047).
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/donors/me").access(AuthorizationManagers.allOf(
                                AuthorityAuthorizationManager.<RequestAuthorizationContext>hasRole("donor"),
                                AuthorizationManagers.not(
                                        AuthorityAuthorizationManager.<RequestAuthorizationContext>hasAnyRole(STAFF))))
                        .requestMatchers("/api/v1/donors/**").hasRole("donor")
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
