package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.putRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Routes and roles of ms-notifications at the gateway: the same rules as its SecurityConfig and
 * docs/openapi/ms-notifications.yaml. Whose messages they are is decided by the service. Every request that passes
 * reaches the WireMock stand-in, which answers 200 to anything.
 */
class NotificationsRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> PEOPLE =
            Set.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor");
    private static final Set<String> DONOR = Set.of("donor");
    private static final String BASE = "/api/v1/notifications";
    private static final String ONE = BASE + "/" + UUID.randomUUID();

    private String token(String... roles) {
        return token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of(roles), 300);
    }

    private WebTestClient.ResponseSpec call(HttpMethod method, String uri, String token) {
        WebTestClient.RequestHeadersSpec<?> spec = client.method(method).uri(uri)
                .header("X-Forwarded-For", randomIp());
        if (token != null) {
            spec = spec.header("Authorization", "Bearer " + token);
        }
        return spec.exchange();
    }

    private void passes(HttpMethod method, String uri, String... roles) {
        NOTIFICATIONS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        NOTIFICATIONS.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        NOTIFICATIONS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        NOTIFICATIONS.verify(0, anyRequestedFor(anyUrl()));
    }

    /** The roles in {@code allowed} pass and every other role is denied; without a token, 401. */
    private void only(Set<String> allowed, HttpMethod method, String uri) {
        for (String role : ALL_ROLES) {
            if (allowed.contains(role)) {
                passes(method, uri, role);
            } else {
                denied(method, uri, role);
            }
        }
        NOTIFICATIONS.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        NOTIFICATIONS.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void theInbox_isOfEveryPerson() {
        only(PEOPLE, HttpMethod.GET, BASE);
        only(PEOPLE, HttpMethod.GET, BASE + "?unread=true&page=0&size=20");
        only(PEOPLE, HttpMethod.GET, BASE + "/unread-count");
        only(PEOPLE, HttpMethod.POST, ONE + "/read");
        only(PEOPLE, HttpMethod.POST, BASE + "/read-all");
    }

    @Test
    void theChannels_areOfTheDonor() {
        only(DONOR, HttpMethod.GET, BASE + "/settings");
        only(DONOR, HttpMethod.PUT, BASE + "/settings");
        only(DONOR, HttpMethod.POST, BASE + "/telegram-links");
        only(DONOR, HttpMethod.DELETE, BASE + "/telegram-link");
    }

    @Test
    void theDeliveryLog_isReadByAuditorsAndAdministratorsOnly() {
        only(Set.of("auditor", "administrator"), HttpMethod.GET, BASE + "/deliveries?status=FAILED");
    }

    @Test
    void theContactRequests_areOfTheAdministratorOnly() {
        only(Set.of("administrator"), HttpMethod.POST, BASE + "/contact-requests");
        only(Set.of("administrator"), HttpMethod.GET, BASE + "/contact-requests?donorId=" + UUID.randomUUID());
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, BASE);
        denied(HttpMethod.GET, BASE + "/settings");
    }

    @Test
    void noOtherPathOrMethodIsReached() {
        denied(HttpMethod.GET, ONE, "administrator");
        denied(HttpMethod.DELETE, ONE, "administrator");
        denied(HttpMethod.POST, BASE, "administrator");
        denied(HttpMethod.POST, BASE + "/deliveries", "administrator");
        denied(HttpMethod.PATCH, BASE + "/settings", "donor");
        denied(HttpMethod.GET, BASE + "/telegram-link", "donor");
    }

    @Test
    void forwardsTheTokenAndTheVersionUnchanged_withoutStrippingThePrefix() {
        String token = token("donor");

        client.put().uri(BASE + "/settings").header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token).header("If-Match", "\"3\"")
                .exchange().expectStatus().isOk();

        NOTIFICATIONS.verify(1, putRequestedFor(urlEqualTo(BASE + "/settings"))
                .withHeader("Authorization", equalTo("Bearer " + token)).withHeader("If-Match", equalTo("\"3\"")));
    }

    @Test
    void aFailureOfTheService_isAnsweredWithItsOwnFallback() {
        NOTIFICATIONS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.GET, BASE, token("donor")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The notifications service is temporarily unavailable. Try again shortly.");
    }

    @Test
    void fallbackOfNotifications_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-notifications", token("donor")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-notifications", null).expectStatus().isUnauthorized();
    }
}
