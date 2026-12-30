package ec.yawar.gateway.security;

import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.Customizer;
import org.springframework.security.config.annotation.web.reactive.EnableWebFluxSecurity;
import org.springframework.security.config.web.server.ServerHttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.ReactiveJwtAuthenticationConverterAdapter;
import org.springframework.security.web.server.SecurityWebFilterChain;
import org.springframework.security.web.server.context.NoOpServerSecurityContextRepository;
import org.springframework.web.cors.CorsConfiguration;
import org.springframework.web.cors.reactive.CorsConfigurationSource;
import org.springframework.web.cors.reactive.UrlBasedCorsConfigurationSource;

/**
 * Edge security: the JWT is validated here and the role is checked per route group; the services validate it again
 * and check resource ownership (defence in depth, T01). Everything not listed is denied.
 */
@Configuration(proxyBeanMethods = false)
@EnableWebFluxSecurity
class SecurityConfig {

    /** Every role of a person: all but the service account of the agent. */
    private static final String[] PEOPLE = {"donor", "recruitment", "logistics", "hospital", "administrator",
        "auditor"};

    @Bean
    SecurityWebFilterChain securityWebFilterChain(ServerHttpSecurity http) {
        JwtAuthenticationConverter converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(new KeycloakRealmRoleConverter());
        return http
                .authorizeExchange(auth -> auth
                        .pathMatchers("/health/live", "/health/ready", "/info").permitAll()
                        // Staff confirm the blood type of a donor and see the correction requests (RF-10).
                        .pathMatchers(HttpMethod.GET, "/api/v1/donors/blood-type-corrections").hasRole("recruitment")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/donors/*/blood-type").hasRole("recruitment")
                        .pathMatchers("/api/v1/donors/**").hasRole("donor")
                        // ms-appointments: the same rules as its own SecurityConfig and docs/openapi/ms-appointments.yaml.
                        // Donation points: any signed-in user reads; recruitment and administrator write.
                        .pathMatchers(HttpMethod.GET, "/api/v1/donation-points", "/api/v1/donation-points/*")
                        .authenticated()
                        .pathMatchers(HttpMethod.POST, "/api/v1/donation-points")
                        .hasAnyRole("recruitment", "administrator")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/donation-points/*")
                        .hasAnyRole("recruitment", "administrator")
                        // Appointments: the donor's own (ownership is checked by the service, T01).
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointments").hasRole("donor")
                        .pathMatchers(HttpMethod.GET, "/api/v1/appointments/me", "/api/v1/appointments/*")
                        .hasRole("donor")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/appointments/*").hasRole("donor")
                        .pathMatchers(HttpMethod.DELETE, "/api/v1/appointments/*").hasRole("donor")
                        // Intake: recruitment only (not even administrator): the donation of an appointment and the
                        // list of a point and day.
                        .pathMatchers(HttpMethod.POST, "/api/v1/appointments/*/donation").hasRole("recruitment")
                        .pathMatchers(HttpMethod.GET, "/api/v1/appointments").hasRole("recruitment")
                        // ms-cold-chain (ADR-049): the fridges, their readings and the dashboard (summary, detail,
                        // excursion history, YAW-244) are logistics data. A donor gets 403.
                        .pathMatchers(HttpMethod.GET, "/api/v1/fridges", "/api/v1/fridges/summary",
                                "/api/v1/fridges/*", "/api/v1/fridges/*/readings", "/api/v1/fridges/*/excursions")
                        .hasRole("logistics")
                        .pathMatchers(HttpMethod.POST, "/api/v1/fridges").hasRole("logistics")
                        // ms-inventory: the same rules as its own SecurityConfig and docs/openapi/ms-inventory.yaml.
                        // A hospital (and the agent) only reads the aggregated stock; logistics change units; an
                        // administrator sets the thresholds; an auditor only reads.
                        .pathMatchers(HttpMethod.GET, "/api/v1/stock")
                        .hasAnyRole("hospital", "logistics", "administrator", "auditor", "agent")
                        .pathMatchers(HttpMethod.GET, "/api/v1/stock/summary", "/api/v1/units", "/api/v1/units/*",
                                "/api/v1/units/*/history", "/api/v1/thresholds")
                        .hasAnyRole("logistics", "administrator", "auditor")
                        .pathMatchers(HttpMethod.PATCH, "/api/v1/units/*/state").hasRole("logistics")
                        .pathMatchers(HttpMethod.POST, "/api/v1/units/*/release").hasRole("logistics")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/thresholds").hasRole("administrator")
                        // ms-distribution: the same rules as its own SecurityConfig and docs/openapi/ms-distribution.yaml.
                        // A hospital touches only its own requests (checked by the service, T01).
                        .pathMatchers(HttpMethod.GET, "/api/v1/requests", "/api/v1/requests/*",
                                "/api/v1/requests/*/history")
                        .hasAnyRole("hospital", "logistics", "administrator", "auditor")
                        .pathMatchers(HttpMethod.POST, "/api/v1/requests").hasAnyRole("hospital", "logistics")
                        .pathMatchers(HttpMethod.POST, "/api/v1/requests/*/cancel").hasRole("hospital")
                        .pathMatchers(HttpMethod.POST, "/api/v1/requests/*/dispatch", "/api/v1/requests/*/deliver")
                        .hasRole("logistics")
                        // ms-traceability: the same rules as its own SecurityConfig and docs/openapi/ms-traceability.yaml.
                        // Read only. Logistics sees the units (the service leaves the donor out), not the ledger.
                        .pathMatchers(HttpMethod.GET, "/api/v1/traceability/units", "/api/v1/traceability/units/*")
                        .hasAnyRole("logistics", "auditor", "administrator")
                        .pathMatchers(HttpMethod.GET, "/api/v1/traceability/events",
                                "/api/v1/traceability/events/export", "/api/v1/traceability/integrity")
                        .hasAnyRole("auditor", "administrator")
                        // The WebSocket brings its token in the first frame, which only ms-notifications reads: a browser
                        // cannot send the header, and a token in the URL would be logged (YAW-378).
                        .pathMatchers(HttpMethod.GET, "/ws").permitAll()
                        // The link of an invitation is opened with no session: the code it carries is the only
                        // proof, and ms-notifications checks it and limits the attempts per address (YAW-410).
                        .pathMatchers(HttpMethod.POST, "/api/v1/notifications/campaigns/unsubscribe").permitAll()
                        // ms-notifications: the same rules as its own SecurityConfig and docs/openapi/ms-notifications.yaml.
                        // Every person has an inbox; the service decides which messages are theirs.
                        .pathMatchers(HttpMethod.GET, "/api/v1/notifications/settings").hasRole("donor")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/notifications/settings").hasRole("donor")
                        .pathMatchers(HttpMethod.POST, "/api/v1/notifications/telegram-links").hasRole("donor")
                        .pathMatchers(HttpMethod.DELETE, "/api/v1/notifications/telegram-link").hasRole("donor")
                        .pathMatchers(HttpMethod.GET, "/api/v1/notifications/deliveries")
                        .hasAnyRole("administrator", "auditor")
                        .pathMatchers(HttpMethod.GET, "/api/v1/notifications/contact-requests").hasRole("administrator")
                        .pathMatchers(HttpMethod.POST, "/api/v1/notifications/contact-requests").hasRole("administrator")
                        .pathMatchers(HttpMethod.GET, "/api/v1/notifications", "/api/v1/notifications/unread-count")
                        .hasAnyRole(PEOPLE)
                        .pathMatchers(HttpMethod.POST, "/api/v1/notifications/*/read", "/api/v1/notifications/read-all")
                        .hasAnyRole(PEOPLE)
                        // ms-campaigns: the same rules as docs/openapi/ms-campaigns.yaml. The auditor only reads;
                        // the service masks the small totals for them.
                        .pathMatchers(HttpMethod.GET, "/api/v1/campaigns", "/api/v1/campaigns/templates",
                                "/api/v1/campaigns/*", "/api/v1/campaigns/*/results")
                        .hasAnyRole("recruitment", "administrator", "auditor")
                        .pathMatchers(HttpMethod.POST, "/api/v1/campaigns", "/api/v1/campaigns/*/audience",
                                "/api/v1/campaigns/*/launch", "/api/v1/campaigns/*/cancel", "/api/v1/campaigns/*/close")
                        .hasAnyRole("recruitment", "administrator")
                        .pathMatchers(HttpMethod.PUT, "/api/v1/campaigns/*").hasAnyRole("recruitment", "administrator")
                        // ms-analytics: the same rules as docs/openapi/ms-analytics.yaml. Donors and hospitals have
                        // no access; the agent reads only the forecast; only an administrator trains.
                        .pathMatchers(HttpMethod.GET, "/api/v1/analytics/dashboard", "/api/v1/analytics/reports",
                                "/api/v1/analytics/models")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor")
                        .pathMatchers(HttpMethod.GET, "/api/v1/analytics/expiry-risk")
                        .hasAnyRole("logistics", "administrator", "auditor")
                        .pathMatchers(HttpMethod.GET, "/api/v1/analytics/forecasts")
                        .hasAnyRole("recruitment", "logistics", "administrator", "auditor", "agent")
                        .pathMatchers(HttpMethod.POST, "/api/v1/analytics/models/train").hasRole("administrator")
                        .pathMatchers(HttpMethod.GET, "/api/v1/analytics/models/runs/*").hasRole("administrator")
                        // Reached only by the circuit breaker's forward: (which does not pass through this
                        // chain); a client calling it directly is denied like any unknown path.
                        .pathMatchers("/fallback/**").denyAll()
                        .anyExchange().denyAll())
                .oauth2ResourceServer(rs -> rs
                        .jwt(jwt -> jwt.jwtAuthenticationConverter(
                                new ReactiveJwtAuthenticationConverterAdapter(converter)))
                        .authenticationEntryPoint(new ProblemAuthenticationEntryPoint())
                        .accessDeniedHandler(new ProblemAccessDeniedHandler()))
                .exceptionHandling(e -> e
                        .authenticationEntryPoint(new ProblemAuthenticationEntryPoint())
                        .accessDeniedHandler(new ProblemAccessDeniedHandler()))
                .cors(Customizer.withDefaults())
                // Stateless bearer-token API: no sessions, cookies, forms or CSRF tokens.
                .csrf(ServerHttpSecurity.CsrfSpec::disable)
                .httpBasic(ServerHttpSecurity.HttpBasicSpec::disable)
                .formLogin(ServerHttpSecurity.FormLoginSpec::disable)
                .logout(ServerHttpSecurity.LogoutSpec::disable)
                .securityContextRepository(NoOpServerSecurityContextRepository.getInstance())
                .build();
    }

    @Bean
    CorsConfigurationSource corsConfigurationSource(CorsProperties properties) {
        CorsConfiguration cors = new CorsConfiguration();
        cors.setAllowedOriginPatterns(properties.allowedOriginPatterns());
        cors.setAllowedMethods(List.of("GET", "POST", "PUT", "PATCH", "DELETE", "OPTIONS"));
        cors.setAllowedHeaders(List.of("Authorization", "Content-Type", "Idempotency-Key", "If-Match", "If-None-Match",
                "traceparent", "tracestate"));
        // Date is not a CORS-safelisted response header: the web client reads it as the server clock.
        cors.setExposedHeaders(List.of("ETag", "Location", "X-Correlation-Id", "X-RateLimit-Remaining", "Retry-After",
                "X-Data-Age", "Content-Disposition", "Date"));
        // Bearer tokens travel in the Authorization header, never in cookies.
        cors.setAllowCredentials(false);
        cors.setMaxAge(3600L);
        UrlBasedCorsConfigurationSource source = new UrlBasedCorsConfigurationSource();
        source.registerCorsConfiguration("/**", cors);
        return source;
    }
}
