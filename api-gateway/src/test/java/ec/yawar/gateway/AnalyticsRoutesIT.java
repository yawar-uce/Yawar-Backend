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
 * Routes and roles of ms-analytics at the gateway (YAW-423): the same rules as docs/openapi/ms-analytics.yaml. Donors
 * and hospitals have no access; the agent only reads the forecast; only an administrator trains. Every request that
 * passes reaches the WireMock stand-in, which answers 200 to anything.
 */
class AnalyticsRoutesIT extends GatewayRedisITSupport {

    private static final List<String> ALL_ROLES =
            List.of("donor", "recruitment", "logistics", "hospital", "administrator", "auditor", "agent");
    private static final Set<String> STAFF = Set.of("recruitment", "logistics", "administrator", "auditor");
    private static final Set<String> STOCK = Set.of("logistics", "administrator", "auditor");
    private static final Set<String> FORECAST = Set.of("recruitment", "logistics", "administrator", "auditor", "agent");
    private static final Set<String> ADMINISTRATOR = Set.of("administrator");
    private static final String BASE = "/api/v1/analytics";
    private static final String RUN = BASE + "/models/runs/" + UUID.randomUUID();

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
        ANALYTICS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isOk();
        ANALYTICS.verify(1, anyRequestedFor(urlEqualTo(uri)));
    }

    private void denied(HttpMethod method, String uri, String... roles) {
        ANALYTICS.resetRequests();
        call(method, uri, token(roles)).expectStatus().isForbidden()
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.status").isEqualTo(403);
        ANALYTICS.verify(0, anyRequestedFor(anyUrl()));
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
        ANALYTICS.resetRequests();
        call(method, uri, null).expectStatus().isUnauthorized();
        ANALYTICS.verify(0, anyRequestedFor(anyUrl()));
    }

    @Test
    void theDashboardAndItsReports_areReadByTheStaffAndTheAuditor() {
        only(STAFF, HttpMethod.GET, BASE + "/dashboard");
        only(STAFF, HttpMethod.GET, BASE + "/dashboard?from=2090-02-03&to=2090-03-04&dataset=DEMO");
        only(STAFF, HttpMethod.GET, BASE + "/reports?format=pdf&from=2090-02-03&to=2090-03-04");
        only(STAFF, HttpMethod.GET, BASE + "/models");
    }

    @Test
    void theExpiryRisk_isReadByLogisticsAdministratorsAndTheAuditor() {
        only(STOCK, HttpMethod.GET, BASE + "/expiry-risk");
    }

    @Test
    void theForecast_isAlsoReadByTheAgent() {
        only(FORECAST, HttpMethod.GET, BASE + "/forecasts");
        only(FORECAST, HttpMethod.GET, BASE + "/forecasts?bloodType=O_NEG&component=RBC");
    }

    @Test
    void aTrainingIsAskedForAndFollowed_onlyByAnAdministrator() {
        only(ADMINISTRATOR, HttpMethod.POST, BASE + "/models/train");
        only(ADMINISTRATOR, HttpMethod.GET, RUN);
    }

    @Test
    void aToken_withoutAnyRole_isDenied() {
        denied(HttpMethod.GET, BASE + "/dashboard");
        denied(HttpMethod.GET, BASE + "/forecasts");
        denied(HttpMethod.POST, BASE + "/models/train");
    }

    @Test
    void noOtherPathOrMethodIsReached() {
        denied(HttpMethod.GET, BASE, "administrator");
        denied(HttpMethod.POST, BASE + "/dashboard", "administrator");
        denied(HttpMethod.DELETE, BASE + "/models", "administrator");
        denied(HttpMethod.POST, BASE + "/models", "administrator");
        denied(HttpMethod.GET, BASE + "/models/train", "administrator");
        denied(HttpMethod.POST, RUN, "administrator");
        denied(HttpMethod.GET, BASE + "/models/runs", "administrator");
        denied(HttpMethod.GET, RUN + "/log", "administrator");
        denied(HttpMethod.POST, BASE + "/reports", "administrator");
        denied(HttpMethod.GET, BASE + "/events", "administrator");
        denied(HttpMethod.GET, BASE + "/archive", "administrator");
        denied(HttpMethod.GET, "/api/v1/analytic/dashboard", "administrator");
    }

    @Test
    void forwardsTheTokenAndTheKeyUnchanged_withoutStrippingThePrefix() {
        String token = token("administrator");

        client.post().uri(BASE + "/models/train").header("X-Forwarded-For", randomIp())
                .header("Authorization", "Bearer " + token).header("Idempotency-Key", "train-2090-03-04")
                .exchange().expectStatus().isOk();

        ANALYTICS.verify(1, postRequestedFor(urlEqualTo(BASE + "/models/train"))
                .withHeader("Authorization", equalTo("Bearer " + token))
                .withHeader("Idempotency-Key", equalTo("train-2090-03-04")));
    }

    @Test
    void aFailureOfTheService_isAnsweredWithItsOwnFallback() {
        ANALYTICS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.GET, BASE + "/dashboard", token("logistics")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON)
                .expectBody().jsonPath("$.detail")
                .isEqualTo("The analytics service is temporarily unavailable. Try again shortly.");
    }

    /** A training is not asked for twice by the gateway: the same 503 for a POST, sent once. */
    @Test
    void aFailedTrainingRequest_isAnsweredWithTheFallback_andSentOnce() {
        ANALYTICS.stubFor(any(anyUrl()).willReturn(serviceUnavailable()));

        call(HttpMethod.POST, BASE + "/models/train", token("administrator")).expectStatus().isEqualTo(503)
                .expectHeader().contentType(MediaType.APPLICATION_PROBLEM_JSON);

        ANALYTICS.verify(1, anyRequestedFor(anyUrl()));
    }

    @Test
    void fallbackOfAnalytics_isNotReachableFromOutside() {
        call(HttpMethod.GET, "/fallback/ms-analytics", token("administrator")).expectStatus().isForbidden();
        call(HttpMethod.GET, "/fallback/ms-analytics", null).expectStatus().isUnauthorized();
    }
}
