package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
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
 * Routes and roles of ms-distribution at the gateway: the same rules as its SecurityConfig and
 * docs/openapi/ms-distribution.yaml. A hospital creates, reads and cancels its requests (the service checks which ones
 * are its own, T01); logistics also creates them for a hospital, dispatches and delivers; an administrator and an
 * auditor only read. Every request that passes reaches the WireMock stand-in, which answers 200 to anything.
 */
class DistributionRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> READERS = Set.of("hospital", "logistics", "administrator", "auditor");
    private static final String REQUESTS = "/api/v1/requests";
    private static final String REQUEST = REQUESTS + "/" + UUID.randomUUID();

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
        DISTRIBUTION.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        DISTRIBUTION.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        DISTRIBUTION.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        DISTRIBUTION.verify(0, anyRequestedFor(anyUrl()));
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
        DISTRIBUTION.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        DISTRIBUTION.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void requests_areReadByHospitalsAndStaff() {
        only(READERS, HttpMethod.GET, REQUESTS);
        only(READERS, HttpMethod.GET, REQUESTS + "?status=PENDING&page=0&size=20");
        only(READERS, HttpMethod.GET, REQUEST);
        only(READERS, HttpMethod.GET, REQUEST + "/history");
    }

    @Test
    void requests_areCreatedByAHospitalOrByLogisticsForOne() {
        only(Set.of("hospital", "logistics"), HttpMethod.POST, REQUESTS);
    }

    @Test
    void aRequest_isCancelledByAHospitalOnly() {
        only(Set.of("hospital"), HttpMethod.POST, REQUEST + "/cancel");
    }

    @Test
    void aRequest_isDispatchedAndDeliveredByLogisticsOnly() {
        only(Set.of("logistics"), HttpMethod.POST, REQUEST + "/dispatch");
        only(Set.of("logistics"), HttpMethod.POST, REQUEST + "/deliver");
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, REQUESTS);
        denied(HttpMethod.POST, REQUESTS);
    }

    @Test
    void forwardsTheTokenTheKeyAndIfMatchUnchanged_withoutStrippingThePrefix() {
        String token = token("hospital");
        String key = UUID.randomUUID().toString();

        client.post().uri(REQUEST + "/cancel").header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token).header("If-Match", "\"3\"").header("Idempotency-Key", key)
                .exchange().expectStatus().isOk();

        DISTRIBUTION.verify(1, postRequestedFor(urlEqualTo(REQUEST + "/cancel"))
                .withHeader("Authorization", equalTo("Bearer " + token))
                .withHeader("If-Match", equalTo("\"3\""))
                .withHeader("Idempotency-Key", equalTo(key)));
    }

    @Test
    void pathsThatTheServiceDoesNotExpose_areDenied() {
        denied(HttpMethod.PUT, REQUEST, "logistics");
        denied(HttpMethod.DELETE, REQUEST, "hospital");
        denied(HttpMethod.POST, REQUEST, "logistics");
        denied(HttpMethod.POST, REQUEST + "/history", "logistics");
        denied(HttpMethod.GET, REQUEST + "/cancel", "hospital");
        denied(HttpMethod.POST, REQUEST + "/reserve", "logistics");
    }

    @Test
    void aFailureOfTheService_isAnsweredWithItsOwnFallback() {
        DISTRIBUTION.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.GET, REQUESTS, token("logistics")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The distribution service is temporarily unavailable. Try again shortly.");
    }

    @Test
    void fallbackOfDistribution_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-distribution", token("logistics")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-distribution", null).expectStatus().isUnauthorized();
    }
}
