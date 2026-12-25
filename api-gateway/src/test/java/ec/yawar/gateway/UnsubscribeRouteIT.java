package ec.yawar.gateway;

import static com.github.tomakehurst.wiremock.client.WireMock.any;
import static com.github.tomakehurst.wiremock.client.WireMock.anyRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.anyUrl;
import static com.github.tomakehurst.wiremock.client.WireMock.equalToJson;
import static com.github.tomakehurst.wiremock.client.WireMock.matching;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.serviceUnavailable;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;

/**
 * The public way out of the invitations (YAW-412): the link of an email opens a page that sends the code with no
 * session, so {@code POST /api/v1/notifications/campaigns/unsubscribe} passes without a token. ms-notifications
 * decides what the code is worth and counts the attempts by the address the gateway forwards.
 */
class UnsubscribeRouteIT extends GatewayRedisITSupport {

    private static final String UNSUBSCRIBE = "/api/v1/notifications/campaigns/unsubscribe";
    private static final String BODY = "{\"code\":\"k3J9-not-a-real-code\"}";

    @Test
    void anybodySendsTheCode_withoutAToken() {
        String address = randomIp();

        client.post().uri(UNSUBSCRIBE).header("X-Forwarded-For", address)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isOk();

        NOTIFICATIONS.verify(1, postRequestedFor(urlEqualTo(UNSUBSCRIBE)).withRequestBody(equalToJson(BODY))
                // The service limits the attempts by this address: it has to arrive.
                .withHeader("X-Forwarded-For", matching("^" + address.replace(".", "\\.") + "(,.*)?$")));
    }

    @Test
    void aPersonWithASessionSendsItToo() {
        String token = token(KEY, UUID.randomUUID().toString(), ISSUER, List.of("yawar-api"), List.of("donor"), 300);

        client.post().uri(UNSUBSCRIBE).header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token)
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isOk();

        NOTIFICATIONS.verify(1, postRequestedFor(urlEqualTo(UNSUBSCRIBE)));
    }

    @Test
    void onlyThatPathAndMethodArePublic() {
        for (HttpMethod method : List.of(HttpMethod.GET, HttpMethod.PUT, HttpMethod.DELETE)) {
            client.method(method).uri(UNSUBSCRIBE).header("X-Forwarded-For", randomIp())
                    .exchange().expectStatus().isUnauthorized();
        }
        client.post().uri(UNSUBSCRIBE + "/again").header("X-Forwarded-For", randomIp())
                .exchange().expectStatus().isUnauthorized();
        client.post().uri("/api/v1/notifications/campaigns").header("X-Forwarded-For", randomIp())
                .exchange().expectStatus().isUnauthorized();

        NOTIFICATIONS.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void aFailureOfTheService_isTheFallbackOfNotifications() {
        NOTIFICATIONS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        client.post().uri(UNSUBSCRIBE).header("X-Forwarded-For", randomIp())
                .contentType(MediaType.APPLICATION_JSON).bodyValue(BODY)
                .exchange().expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The notifications service is temporarily unavailable. Try again shortly.");
    }
}
