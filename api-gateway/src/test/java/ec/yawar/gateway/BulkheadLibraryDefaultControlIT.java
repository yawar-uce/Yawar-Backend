package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.get;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;
import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/**
 * Negative control of {@link BulkheadDefaultIT}: the same burst of 45 with the limit of ms-donors forced to 25 (the
 * library's hidden default) is rejected above the 25th call. It shows that the burst and the sampling of
 * BulkheadDefaultIT are able to detect that limit, so its success is not an accident of timing.
 */
@DirtiesContext
@TestPropertySource(properties = {
        "yawar.gateway.circuit-breaker.max-concurrent-calls-by-service.ms-donors=25",
        "yawar.gateway.circuit-breaker.time-limit=5s",
        "spring.cloud.gateway.server.webflux.httpclient.response-timeout=5s"})
class BulkheadLibraryDefaultControlIT extends BulkheadITSupport {

    @Test
    void sameBurstWithTheLimitForcedTo25_isRejectedAboveTheTwentyFifthCall() throws Exception {
        DONORS.stubFor(get(urlPathEqualTo("/api/v1/donors/me"))
                .willReturn(aResponse().withStatus(200).withHeader("Content-Type", "application/json")
                        .withBody("{\"donor\":true}").withFixedDelay(1800)));

        List<BulkheadITSupport.Answer> answers = burst(45);

        assertThat(statuses(answers)).isEqualTo(Map.of(200, 25L, 503, 20L));
        assertThat(peakInFlight).as("calls in flight at once").isEqualTo(25);
    }
}
