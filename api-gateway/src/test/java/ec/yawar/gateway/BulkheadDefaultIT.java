package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4JCircuitBreakerFactory;
import org.springframework.cloud.circuitbreaker.resilience4j.ReactiveResilience4jBulkheadProvider;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;
import reactor.core.publisher.Mono;

/**
 * The limits of {@code application.yml} (YAW-33 load test finding): the library's hidden limit of 25 concurrent calls
 * per route made 100 simultaneous requests fail and open the circuit. 45 simultaneous requests, more than 25 and fewer
 * than the 50 configured for ms-donors, must all get through, and the sampled permits prove that more than 25 calls
 * were really in flight at once (so the test cannot pass by the requests arriving one after the other). The same burst
 * with the limit forced to 25 is {@link BulkheadLibraryDefaultControlIT}. Own context (and closed afterwards) as the
 * circuit state is checked.
 */
@DirtiesContext
@TestPropertySource(properties = {
        // The upstream answers after 1.8 s: far longer than it takes to release the burst, below the time limit.
        "yawar.gateway.circuit-breaker.time-limit=5s",
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=5s"})
class BulkheadDefaultIT extends BulkheadITSupport {

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;
    @Autowired
    private ReactiveResilience4jBulkheadProvider bulkheadProvider;
    @Autowired
    private ReactiveResilience4JCircuitBreakerFactory breakerFactory;

    @Test
    void burstAboveTheLibraryDefaultOf25_butBelowTheConfiguredLimit_allGetThrough() throws Exception {
        DONORS.stubFor(get(urlPathEqualTo("/api/v1/donors/me"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"donor\":true}").withFixedDelay(1800)));

        List<BulkheadITSupport.Answer> answers = burst(45);

        assertThat(statuses(answers)).isEqualTo(Map.of(200, 45L));
        DONORS.verify(45, getRequestedFor(urlPathEqualTo("/api/v1/donors/me")));
        // More than the 25 of the library were in flight at once, so the limit that applied is the configured one.
        assertThat(peakInFlight).as("calls in flight at once").isGreaterThan(25);
        CircuitBreaker breaker = circuitBreakers.circuitBreaker("ms-donors");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();
        assertThat(bulkheads.bulkhead("ms-donors").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(50);
        assertThat(bulkheads.bulkhead("ms-donors").getBulkheadConfig().getMaxWaitDuration()).isZero();
        // The other route has its own bulkhead (created by the warm-up call of burst()).
        assertThat(bulkheads.bulkhead("ms-appointments").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(50);
    }

    @Test
    void aRouteWithoutItsOwnLimit_getsTheGlobalDefault_notTheLibraryOf25() {
        // Any route id, also one added later (ms-cold-chain, ...): the factory default applies to it.
        bulkheadProvider.decorateMono("a-route-added-later", Map.of(), Mono.just("ok")).block();
        breakerFactory.create("a-route-added-later").run(Mono.just("ok")).block();

        assertThat(bulkheads.find("a-route-added-later")).isPresent().get()
                .satisfies(b -> assertThat(b.getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(200));
        assertThat(circuitBreakers.find("a-route-added-later")).isPresent().get().satisfies(cb -> {
            // The library default window is 100 calls; ours is 20, and a rejected call is ignored.
            assertThat(cb.getCircuitBreakerConfig().getSlidingWindowSize()).isEqualTo(20);
            assertThat(cb.getCircuitBreakerConfig().getFailureRateThreshold()).isEqualTo(50f);
        });
    }
}
