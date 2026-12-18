package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlPathEqualTo;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.annotation.DirtiesContext;
import org.springframework.test.context.TestPropertySource;

/** Own context (and closed afterwards): the circuit state must not leak into the other test classes. */
@DirtiesContext
@TestPropertySource(properties = "yawar.gateway.circuit-breaker.wait-in-open-state=30s")
class AppointmentsCircuitBreakerIT extends GatewayRedisITSupport {

    private static final String MINE = "/api/v1/appointments/me";

    private String donor() {
        return token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of("donor"), 300);
    }

    @Test
    void msAppointmentsFailing_opensItsOwnCircuit_andLeavesMsDonorsAlone() {
        APPOINTMENTS.stubFor(any(urlPathEqualTo(MINE)).willReturn(aResponse().withStatus(503)));
        String token = donor();

        client.get().uri(MINE).header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectHeader().doesNotExist("Retry-After")
                .expectBody().jsonPath("$.detail").value(d -> org.assertj.core.api.Assertions.assertThat(d.toString())
                        .contains("appointments service"));
        for (int i = 1; i < 20; i++) {
            client.get().uri(MINE).header("Authorization", "Bearer " + token).exchange()
                    .expectStatus().isEqualTo(503);
        }
        APPOINTMENTS.verify(20, anyRequestedFor(urlPathEqualTo(MINE)));

        // Open: the service is not called any more and the client is told when to come back.
        client.get().uri(MINE).header("Authorization", "Bearer " + token).exchange()
                .expectStatus().isEqualTo(503)
                .expectHeader().valueEquals("Retry-After", "30");
        APPOINTMENTS.verify(20, anyRequestedFor(urlPathEqualTo(MINE)));

        // The circuit of ms-donors is another instance: it keeps answering.
        getMe(token).exchange().expectStatus().isOk();
    }
}
