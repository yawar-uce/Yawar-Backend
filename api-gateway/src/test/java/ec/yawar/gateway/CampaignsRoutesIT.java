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
 * Routes and roles of ms-campaigns at the gateway (YAW-412): the same rules as docs/openapi/ms-campaigns.yaml. The
 * auditor only reads; donors, logistics, hospitals and the agent have no access. Every request that passes reaches the
 * WireMock stand-in, which answers 200 to anything.
 */
class CampaignsRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> READ = Set.of("recruitment", "administrator", "auditor");
    private static final Set<String> RUN = Set.of("recruitment", "administrator");
    private static final String BASE = "/api/v1/campaigns";
    private static final String ONE = BASE + "/" + UUID.randomUUID();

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
        CAMPAIGNS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        CAMPAIGNS.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        CAMPAIGNS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        CAMPAIGNS.verify(0, anyRequestedFor(anyUrl()));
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
        CAMPAIGNS.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        CAMPAIGNS.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void theCampaignsAndTheirResults_areReadByWhoRunsThemAndByTheAuditor() {
        only(READ, HttpMethod.GET, BASE);
        only(READ, HttpMethod.GET, BASE + "?status=ACTIVE&page=0&size=20");
        only(READ, HttpMethod.GET, BASE + "/templates");
        only(READ, HttpMethod.GET, ONE);
        only(READ, HttpMethod.GET, ONE + "/results");
    }

    @Test
    void aCampaignIsCreatedChangedAndMoved_onlyByRecruitmentAndAdministrators() {
        only(RUN, HttpMethod.POST, BASE);
        only(RUN, HttpMethod.PUT, ONE);
        only(RUN, HttpMethod.POST, ONE + "/audience");
        only(RUN, HttpMethod.POST, ONE + "/launch");
        only(RUN, HttpMethod.POST, ONE + "/cancel");
        only(RUN, HttpMethod.POST, ONE + "/close");
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, BASE);
        denied(HttpMethod.GET, ONE + "/results");
        denied(HttpMethod.POST, ONE + "/launch");
    }

    @Test
    void noOtherPathOrMethodIsReached() {
        denied(HttpMethod.DELETE, ONE, "administrator");
        denied(HttpMethod.PATCH, ONE, "administrator");
        denied(HttpMethod.PUT, BASE, "administrator");
        denied(HttpMethod.POST, ONE, "administrator");
        denied(HttpMethod.POST, ONE + "/results", "administrator");
        denied(HttpMethod.GET, ONE + "/launch/again", "administrator");
        denied(HttpMethod.GET, ONE + "/invitations", "administrator");
        denied(HttpMethod.POST, ONE + "/reopen", "administrator");
        denied(HttpMethod.GET, "/api/v1/campaign", "administrator");
    }

    @Test
    void forwardsTheTokenTheVersionAndTheKeyUnchanged_withoutStrippingThePrefix() {
        String token = token("recruitment");

        client.post().uri(ONE + "/launch").header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token).header("If-Match", "\"3\"")
                .header("Idempotency-Key", "launch-2090-03-04")
                .exchange().expectStatus().isOk();

        CAMPAIGNS.verify(1, postRequestedFor(urlEqualTo(ONE + "/launch"))
                .withHeader("Authorization", equalTo("Bearer " + token)).withHeader("If-Match", equalTo("\"3\""))
                .withHeader("Idempotency-Key", equalTo("launch-2090-03-04")));
    }

    @Test
    void aFailureOfTheService_isAnsweredWithItsOwnFallback() {
        CAMPAIGNS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.GET, BASE, token("recruitment")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The campaigns service is temporarily unavailable. Try again shortly.");
    }

    /** A launch is not repeated by the gateway: the answer of the fallback is the same 503, for a POST too. */
    @Test
    void aFailedLaunch_isAnsweredWithTheFallback_andSentOnce() {
        CAMPAIGNS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.POST, ONE + "/launch", token("administrator")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);

        CAMPAIGNS.verify(1, anyRequestedFor(anyUrl()));
    }

    @Test
    void fallbackOfCampaigns_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-campaigns", token("administrator")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-campaigns", null).expectStatus().isUnauthorized();
    }
}
