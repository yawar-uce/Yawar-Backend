package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.ok;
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
 * Routes and roles of ms-traceability at the gateway: the same rules as its SecurityConfig and
 * docs/openapi/ms-traceability.yaml. Logistics, an auditor and an administrator read the chain of the units; only the
 * last two read the ledger. That logistics never gets the donor is checked by the service. Every request that passes
 * reaches the WireMock stand-in, which answers 200 to anything.
 */
class TraceabilityRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> UNIT_READERS = Set.of("logistics", "auditor", "administrator");
    private static final Set<String> LEDGER_READERS = Set.of("auditor", "administrator");
    private static final String BASE = "/api/v1/traceability";
    private static final String UNIT = BASE + "/units/" + UUID.randomUUID();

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
        TRACEABILITY.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        TRACEABILITY.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        TRACEABILITY.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        TRACEABILITY.verify(0, anyRequestedFor(anyUrl()));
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
        TRACEABILITY.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        TRACEABILITY.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void theUnits_areReadByLogisticsAuditorsAndAdministrators() {
        only(UNIT_READERS, HttpMethod.GET, BASE + "/units");
        only(UNIT_READERS, HttpMethod.GET, BASE + "/units?requestId=" + UUID.randomUUID() + "&page=0&size=20");
        only(UNIT_READERS, HttpMethod.GET, UNIT);
    }

    @Test
    void theLedger_isReadByAuditorsAndAdministratorsOnly() {
        only(LEDGER_READERS, HttpMethod.GET, BASE + "/events");
        only(LEDGER_READERS, HttpMethod.GET, BASE + "/events/export?from=2026-12-01&to=2026-12-23");
        only(LEDGER_READERS, HttpMethod.GET, BASE + "/integrity?fromPosition=1");
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, BASE + "/units");
        denied(HttpMethod.GET, BASE + "/events");
    }

    @Test
    void nothingIsWrittenAndNoOtherPathIsReached() {
        for (HttpMethod method : List.of(HttpMethod.POST, HttpMethod.PUT, HttpMethod.PATCH, HttpMethod.DELETE)) {
            denied(method, BASE + "/events", "administrator");
            denied(method, UNIT, "administrator");
        }
        denied(HttpMethod.GET, BASE, "administrator");
        denied(HttpMethod.GET, UNIT + "/history", "administrator");
        denied(HttpMethod.GET, BASE + "/events/1", "administrator");
    }

    @Test
    void forwardsTheTokenUnchanged_withoutStrippingThePrefix() {
        String token = token("auditor");

        call(HttpMethod.GET, BASE + "/events", token).expectStatus().isOk();

        TRACEABILITY.verify(1, getRequestedFor(urlEqualTo(BASE + "/events"))
                .withHeader("Authorization", equalTo("Bearer " + token)));
    }

    @Test
    void aFailureOfTheService_isAnsweredWithItsOwnFallback() {
        TRACEABILITY.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.GET, BASE + "/units", token("logistics")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The traceability service is temporarily unavailable. Try again shortly.");
    }

    @Test
    void aFileThatTakesLongerThanTheTimeLimit_arrivesWhole() {
        String line = "0123456789".repeat(20) + "\n";
        TRACEABILITY.stubFor(any(anyUrl()).willReturn(ok(line.repeat(30)).withHeader("Content-Type", "text/csv")
                .withHeader("Content-Disposition", "attachment; filename=\"e.csv\"").withChunkedDribbleDelay(30, 3000)));

        call(HttpMethod.GET, BASE + "/events/export?from=2026-12-01&to=2026-12-23", token("auditor"))
                .expectStatus().isOk().expectHeader().exists("Content-Disposition")
                .expectBody(String.class).isEqualTo(line.repeat(30));
    }

    @Test
    void fallbackOfTraceability_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-traceability", token("logistics")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-traceability", null).expectStatus().isUnauthorized();
    }
}
