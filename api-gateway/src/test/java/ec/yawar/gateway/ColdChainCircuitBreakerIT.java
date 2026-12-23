package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.resilience4j.bulkhead.BulkheadRegistry;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** Own context (and closed afterwards): the circuit state must not leak into the other test classes. */
@DirtiesContext
@TestPropertySource(properties = "yawar.gateway.circuit-breaker.wait-in-open-state=30s")
class ColdChainCircuitBreakerIT extends GatewayRedisITSupport {

    private static final String FRIDGES = "/api/v1/fridges";

    @Autowired
    private BulkheadRegistry bulkheads;
    @Autowired
    private CircuitBreakerRegistry circuitBreakers;

    private String logistics() {
        return token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of("logistics"), 300);
    }

    @Test
    void msColdChainFailing_opensItsOwnCircuit_andLeavesTheOthersAlone() {
        COLD_CHAIN.stubFor(any(urlPathEqualTo(FRIDGES)).willReturn(aResponse().withStatus(503)));
        String token = logistics();

        // Plain 503, never data: the detail names the service and there is no Retry-After while the circuit is closed.
        client.get().uri(FRIDGES).header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().doesNotExist("Retry-After")
                .expectBody().jsonPath("$.detail").value(d -> org.assertj.core.api.Assertions.assertThat(d.toString())
                        .contains("cold chain service"));
        for (int i = 1; i < 20; i++) {
            client.get().uri(FRIDGES).header("Authorization", "Bearer " + token).exchange()
                    .expectStatus().isEqualTo(503);
        }
        COLD_CHAIN.verify(20, anyRequestedFor(urlPathEqualTo(FRIDGES)));

        // Open: the service is not called any more and the client is told when to come back.
        client.get().uri(FRIDGES).header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "30");
        COLD_CHAIN.verify(20, anyRequestedFor(urlPathEqualTo(FRIDGES)));

        // The circuits of the other services are other instances: ms-donors keeps answering.
        getMe(donorToken()).exchange().expectStatus().isOk();

        // The route has no setting of its own and still gets the configured defaults, not the library's (25 calls,
        // a window of 100): the bulkhead of the global default and the circuit of the other services.
        assertThat(bulkheads.bulkhead("ms-cold-chain").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(200);
        assertThat(circuitBreakers.circuitBreaker("ms-cold-chain").getCircuitBreakerConfig().getSlidingWindowSize())
                .isEqualTo(20);
    }
}
