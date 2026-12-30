package ec.yawar.notifications.infrastructure.security;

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
 * listed is denied.
 */
@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    private static final String[] READERS = {"donor", "recruitment", "logistics", "hospital", "administrator",
        "auditor"};

    /** Also for the token of the first frame of {@code /ws}. */
    @Bean
    JwtAuthenticationConverter jwtAuthenticationConverter() {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return converter;
    }

    @Bean
    SecurityFilterChain securityFilterChain(HttpSecurity http, JwtAuthenticationConverter jwtConverter) throws Exception {
        return http
                .authorizeHttpRequests(auth -> auth
                        // Error dispatches render the status of an already-authorized request (404, 400…).
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers("/health/live", "/health/ready", "/info").permitAll()
                        .requestMatchers("/v3/api-docs/**", "/swagger-ui/**", "/swagger-ui.html").permitAll()
                        // Whose data it is comes from the token, never from the request.
                        .requestMatchers(HttpMethod.GET, "/api/v1/notifications/settings").hasRole("donor")
                        .requestMatchers(HttpMethod.PUT, "/api/v1/notifications/settings").hasRole("donor")
                        .requestMatchers(HttpMethod.POST, "/api/v1/notifications/telegram-links").hasRole("donor")
                        .requestMatchers(HttpMethod.DELETE, "/api/v1/notifications/telegram-link").hasRole("donor")
                        .requestMatchers(HttpMethod.GET, "/api/v1/notifications", "/api/v1/notifications/unread-count")
                        .hasAnyRole(READERS)
                        .requestMatchers(HttpMethod.POST, "/api/v1/notifications/*/read",
                                "/api/v1/notifications/read-all").hasAnyRole(READERS)
                        .requestMatchers(HttpMethod.GET, "/api/v1/notifications/deliveries")
                        .hasAnyRole("administrator", "auditor")
                        .requestMatchers(HttpMethod.GET, "/api/v1/notifications/contact-requests")
                        .hasRole("administrator")
                        .requestMatchers(HttpMethod.POST, "/api/v1/notifications/contact-requests")
                        .hasRole("administrator")
                        // Who stops the invitations from an email does not sign in: the code of the link is the proof.
                        .requestMatchers(HttpMethod.POST, "/api/v1/notifications/campaigns/unsubscribe").permitAll()
                        // The handshake carries no token; the first frame does, and nothing is sent before it.
                        .requestMatchers(HttpMethod.GET, "/ws").permitAll()
                        .anyRequest().denyAll())
                .oauth2ResourceServer(rs -> rs.jwt(jwt -> jwt.jwtAuthenticationConverter(jwtConverter)))
                // Stateless bearer-token API: no sessions, no cookies, so no CSRF tokens.
                .csrf(csrf -> csrf.disable())
                .sessionManagement(s -> s.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .build();
    }
}
