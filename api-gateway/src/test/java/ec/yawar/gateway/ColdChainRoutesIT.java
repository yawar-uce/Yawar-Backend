package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalTo;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.test.web.reactive.server.WebTestClient;

/**
 * Routes and roles of ms-cold-chain at the gateway (ADR-049): the same rules as its SecurityConfig. Fridges and
 * readings, and the dashboard of YAW-244 (summary, detail, excursion history), are for the logistics role only.
 * Every request that passes reaches the WireMock stand-in, which answers 200 to anything.
 */
class ColdChainRoutesIT extends GatewayRedisITSupport {

    private static final String FRIDGES = "/api/v1/fridges";
    private static final String ID = UUID.randomUUID().toString();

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
        COLD_CHAIN.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        COLD_CHAIN.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        COLD_CHAIN.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        COLD_CHAIN.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void fridges_areForLogisticsOnly() {
        String readings = FRIDGES + "/" + ID + "/readings?from=2026-12-01T00:00:00Z&to=2026-12-02T00:00:00Z";
        passes(HttpMethod.GET, FRIDGES, "logistics");
        passes(HttpMethod.POST, FRIDGES, "logistics");
        passes(HttpMethod.GET, readings, "logistics");

        for (String role : List.of("donor", "recruitment", "hospital", "administrator", "auditor")) {
            denied(HttpMethod.GET, FRIDGES, role);
            denied(HttpMethod.POST, FRIDGES, role);
            denied(HttpMethod.GET, readings, role);
        }
    }

    @Test
    void dashboard_isForLogisticsOnly() {
        String excursions = FRIDGES + "/" + ID + "/excursions?status=OPEN&page=0&size=20";
        List<String> uris = List.of(FRIDGES + "/summary", FRIDGES + "/" + ID, excursions);
        for (String uri : uris) {
            passes(HttpMethod.GET, uri, "logistics");
            for (String role : List.of("donor", "recruitment", "hospital", "administrator", "auditor")) {
                denied(HttpMethod.GET, uri, role);
            }
            COLD_CHAIN.resetRequests();
            call(HttpMethod.GET, uri, null).expectStatus().isUnauthorized();
            COLD_CHAIN.verify(0, anyRequestedFor(anyUrl()));
        }
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, FRIDGES);
    }

    @Test
    void withoutToken_returns401() {
        call(HttpMethod.GET, FRIDGES, null).expectStatus().isUnauthorized();
        call(HttpMethod.POST, FRIDGES, null).expectStatus().isUnauthorized();
        COLD_CHAIN.verify(0, anyRequestedFor(urlPathEqualTo(FRIDGES)));
    }

    @Test
    void forwardsTheTokenAndTheQueryUnchanged_withoutStrippingThePrefix() {
        String token = token("logistics");
        String uri = FRIDGES + "/" + ID + "/readings?from=2026-12-01T00:00:00Z&to=2026-12-02T00:00:00Z";

        call(HttpMethod.GET, uri, token).expectStatus().isOk();

        COLD_CHAIN.verify(1, getRequestedFor(urlEqualTo(uri))
                .withHeader("Authorization", equalTo("Bearer " + token)));
    }

    @Test
    void pathsThatTheServiceDoesNotExpose_areDenied() {
        denied(HttpMethod.DELETE, FRIDGES + "/" + ID, "logistics");
        denied(HttpMethod.PUT, FRIDGES + "/" + ID, "logistics");
        denied(HttpMethod.POST, FRIDGES + "/summary", "logistics");
        denied(HttpMethod.POST, FRIDGES + "/" + ID + "/excursions", "logistics");
        denied(HttpMethod.GET, FRIDGES + "/" + ID + "/readings/extra", "logistics");
        denied(HttpMethod.GET, FRIDGES + "/" + ID + "/excursions/extra", "logistics");
    }

    @Test
    void fallbackOfColdChain_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-cold-chain", token("logistics")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-cold-chain", null).expectStatus().isUnauthorized();
    }
}
