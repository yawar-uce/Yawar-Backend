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
 * Routes and roles of ms-appointments at the gateway: the same rules as its SecurityConfig and
 * docs/openapi/ms-appointments.yaml. Every request that passes the gateway reaches the WireMock stand-in, which
 * answers 200 to anything.
 */
class AppointmentsRoutesIT extends GatewayRedisITSupport {

    private static final String POINTS = "/api/v1/donation-points";
    private static final String APPT = "/api/v1/appointments";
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
        APPOINTMENTS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        APPOINTMENTS.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        APPOINTMENTS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        APPOINTMENTS.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void donationPoints_areReadByAnyoneSignedIn() {
        for (String role : List.of("donor", "recruitment", "administrator", "logistics")) {
            passes(HttpMethod.GET, POINTS, role);
            passes(HttpMethod.GET, POINTS + "/" + ID, role);
        }
        // The service decides what a token without roles sees; the gateway only requires a valid token.
        passes(HttpMethod.GET, POINTS);
    }

    @Test
    void donationPoints_areWrittenOnlyByRecruitmentAndAdministrator() {
        for (String role : List.of("recruitment", "administrator")) {
            passes(HttpMethod.POST, POINTS, role);
            passes(HttpMethod.PUT, POINTS + "/" + ID, role);
        }
        for (String role : List.of("donor", "logistics", "hospital", "auditor")) {
            denied(HttpMethod.POST, POINTS, role);
            denied(HttpMethod.PUT, POINTS + "/" + ID, role);
        }
    }

    @Test
    void donationPoints_cannotBeDeletedThroughTheGateway() {
        denied(HttpMethod.DELETE, POINTS + "/" + ID, "administrator");
        denied(HttpMethod.PATCH, POINTS + "/" + ID, "recruitment");
    }

    @Test
    void appointments_areTheDonorsOwn() {
        passes(HttpMethod.POST, APPT,"donor");
        passes(HttpMethod.GET, APPT + "/me?page=0&size=10", "donor");
        passes(HttpMethod.GET, APPT + "/" + ID, "donor");
        passes(HttpMethod.PUT, APPT + "/" + ID, "donor");
        passes(HttpMethod.DELETE, APPT + "/" + ID, "donor");

        for (String role : List.of("recruitment", "administrator", "logistics")) {
            denied(HttpMethod.POST, APPT,role);
            denied(HttpMethod.GET, APPT + "/me", role);
            denied(HttpMethod.GET, APPT + "/" + ID, role);
            denied(HttpMethod.PUT, APPT + "/" + ID, role);
            denied(HttpMethod.DELETE, APPT + "/" + ID, role);
        }
    }

    @Test
    void intake_isOnlyForRecruitment_notEvenAdministrator() {
        String list = APPT + "?pointId=" + ID + "&date=2026-12-14";
        String donation = APPT + "/" + ID + "/donation";

        passes(HttpMethod.GET, list, "recruitment");
        passes(HttpMethod.POST, donation, "recruitment");

        for (String role : List.of("donor", "administrator", "logistics")) {
            denied(HttpMethod.GET, list, role);
            denied(HttpMethod.POST, donation, role);
        }
    }

    @Test
    void forwardsTheTokenAndTheQueryUnchanged_withoutStrippingThePrefix() {
        String token = token("recruitment");
        String uri = APPT + "?pointId=" + ID + "&date=2026-12-14";

        call(HttpMethod.GET, uri, token).expectStatus().isOk();

        APPOINTMENTS.verify(1, getRequestedFor(urlEqualTo(uri))
                .withHeader("Authorization", equalTo("Bearer " + token)));
    }

    @Test
    void withoutToken_returns401() {
        call(HttpMethod.GET, POINTS, null).expectStatus().isUnauthorized();
        call(HttpMethod.POST, APPT,null).expectStatus().isUnauthorized();
        APPOINTMENTS.verify(0, anyRequestedFor(urlPathEqualTo(POINTS)));
        APPOINTMENTS.verify(0, anyRequestedFor(urlPathEqualTo(APPT)));
    }

    @Test
    void pathsThatTheServiceDoesNotExpose_areDenied() {
        denied(HttpMethod.GET, APPT + "/" + ID + "/donation", "recruitment");
        denied(HttpMethod.GET, "/api/v1/appointments/" + ID + "/other/deeper", "donor");
        denied(HttpMethod.GET, "/api/v1/donation-points/" + ID + "/slots/extra", "administrator");
    }

    @Test
    void fallbackOfAppointments_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-appointments", token("donor")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-appointments", null).expectStatus().isUnauthorized();
    }
}
