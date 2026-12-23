package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.getRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.resilience4j.circuitbreaker.CircuitBreaker;
import io.github.resilience4j.circuitbreaker.CircuitBreakerRegistry;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * A bulkhead of 10 calls and a slow service: the callers beyond the 10th are rejected at once with 503 + a short
 * Retry-After, and that is no failure of the service, so the circuit stays closed. Every rejection is counted in
 * {@code yawar.gateway.bulkhead.rejected}. The test asserts the calls in flight at once (sampled permits), and its
 * margin is the 3 s the service takes against the few milliseconds it takes to release the burst. Own context (and
 * closed afterwards): the bulkhead limit is not the one of the other test classes.
 */
@DirtiesContext
@TestPropertySource(properties = {
        "yawar.gateway.circuit-breaker.max-concurrent-calls-by-service.ms-donors=10",
        // The upstream answers after 3 s: far longer than it takes to release the burst, below the time limit.
        "yawar.gateway.circuit-breaker.time-limit=8s",
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=8s"})
class BulkheadFullIT extends BulkheadITSupport {

    private static final int LIMIT = 10;
    private static final int OVERFLOW = 50;

    @Autowired
    private CircuitBreakerRegistry circuitBreakers;
    @Autowired
    private MeterRegistry meters;

    @Test
    void burstAboveTheBulkhead_rejectsExactlyTheOverflow_keepsTheCircuitClosed_countsTheRejections() throws Exception {
        DONORS.stubFor(get(urlPathEqualTo("/api/v1/donors/me"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"donor\":true}").withFixedDelay(3000)));

        List<BulkheadITSupport.Answer> answers = burst(LIMIT + OVERFLOW);

        // All permits were taken at the same time, and the service saw only the admitted calls.
        assertThat(peakInFlight).as("calls in flight at once").isEqualTo(LIMIT);
        assertThat(statuses(answers)).isEqualTo(java.util.Map.of(200, (long) LIMIT, 503, (long) OVERFLOW));
        DONORS.verify(LIMIT, getRequestedFor(urlPathEqualTo("/api/v1/donors/me")));
        // Rejections: short Retry-After (not the 30 s of an open circuit), problem+json with the correlation id.
        answers.stream().filter(a -> a.status() == 503).forEach(a -> {
            assertThat(a.retryAfter()).isEqualTo("1");
            assertThat(a.contentType()).startsWith(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            assertThat(a.body()).contains("\"status\":503").contains("\"correlationId\":\"")
                    .contains("Too many requests");
        });
        // One increment per rejection, tagged with the route.
        assertThat(meters.get("yawar.gateway.bulkhead.rejected").tag("service", "ms-donors").counter().count())
                .isEqualTo((double) OVERFLOW);

        // The bulkhead is the configured one, not the library default of 25, and the breaker did not see a failure.
        assertThat(bulkheads.bulkhead("ms-donors").getBulkheadConfig().getMaxConcurrentCalls()).isEqualTo(LIMIT);
        CircuitBreaker breaker = circuitBreakers.circuitBreaker("ms-donors");
        assertThat(breaker.getState()).isEqualTo(CircuitBreaker.State.CLOSED);
        assertThat(breaker.getMetrics().getNumberOfFailedCalls()).isZero();

        // The permits came back: the next request goes through.
        DONORS.resetRequests();
        client.mutate().responseTimeout(java.time.Duration.ofSeconds(30)).build()
                .get().uri("/api/v1/donors/me").header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + donorToken())
                .exchange().expectStatus().isOk();
        assertThat(bulkheads.bulkhead("ms-donors").getMetrics().getAvailableConcurrentCalls()).isEqualTo(LIMIT);
    }
}
