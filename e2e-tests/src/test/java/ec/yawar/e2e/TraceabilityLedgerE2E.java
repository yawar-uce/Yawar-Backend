package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.restassured.response.Response;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Stream;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The ledger of ms-traceability through the API Gateway (YAW-383): who may read it, that an event of another service
 * reaches it over RabbitMQ without personal data, and that its hash chain is whole.
 *
 * <p>ms-traceability is an optional compose profile ({@code make up PROFILE="platform traceability"}). Without it the
 * route answers 503 and the tests are skipped, unless {@code E2E_REQUIRE_TRACEABILITY=true} makes its absence a failure.
 */
@ExtendWith(E2eEnvironment.class)
class TraceabilityLedgerE2E {

    private static final String BASE = "/api/v1/traceability";
    private static final String UNITS = BASE + "/units";
    private static final String EVENTS = BASE + "/events";
    private static final String EXPORT = EVENTS + "/export";
    private static final String INTEGRITY = BASE + "/integrity";
    private static final boolean REQUIRED = "true".equals(System.getenv("E2E_REQUIRE_TRACEABILITY"));
    /** After a start the gateway may still be learning where the service is (Eureka); a run without it goes on soon. */
    private static final Duration REACHABLE = Duration.ofSeconds(REQUIRED ? 120 : 10);
    private static final Duration RECORDED = Duration.ofSeconds(60);
    /** Under the limit of 60 requests a minute per user. */
    private static final Duration POLL = Duration.ofSeconds(2);

    @BeforeAll
    static void requireTraceability(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        int[] last = {-1};
        try {
            await().atMost(REACHABLE).pollInterval(POLL).until(() -> {
                last[0] = get(stack, logistics, UNITS + "?size=1").statusCode();
                // Anything but "not there yet" ends the wait: a 401 or a 403 is a failure, not a reason to skip.
                return last[0] != 503;
            });
        } catch (ConditionTimeoutException e) {
            String reason = "ms-traceability is not reachable through the gateway (GET " + UNITS + " answered " + last[0]
                    + "): start the compose profile traceability";
            if (REQUIRED) {
                throw new IllegalStateException(reason, e);
            }
            Assumptions.abort(reason);
        }
        assertThat(last[0]).as("GET %s as logistics", UNITS).isEqualTo(200);
    }

    private static List<String> endpoints() {
        String today = LocalDate.now(AppointmentsApi.ECUADOR).toString();
        return List.of(UNITS, UNITS + "/" + UUID.randomUUID(), EVENTS, EXPORT + "?from=" + today + "&to=" + today, INTEGRITY);
    }

    @Test
    void e2e_traceability_withoutToken_everyEndpointReturns401(E2eEnvironment.Stack stack) {
        assertAll(endpoints().stream().map(path -> () ->
                assertThat(given().baseUri(stack.gateway()).get(path).statusCode()).as("GET %s", path).isEqualTo(401)));
    }

    @Test
    void e2e_traceability_donorRecruitmentAndNoRole_everyEndpointReturns403(E2eEnvironment.Stack stack) {
        List<String> tokens = List.of(stack.newDonor().token(), stack.recruitment().token(), stack.noDonorToken);
        assertAll(tokens.stream().flatMap(token -> endpoints().stream().map(path -> () ->
                assertThat(get(stack, token, path).statusCode()).as("GET %s", path).isEqualTo(403))));
    }

    @Test
    void e2e_traceability_logistics_readsUnits_butNeitherTheLedgerNorTheDonors(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();

        Response units = get(stack, logistics, UNITS + "?size=5");
        assertThat(units.statusCode()).isEqualTo(200);
        assertThat(units.asString()).doesNotContain("donorId");

        Response unknown = get(stack, logistics, UNITS + "/" + UUID.randomUUID());
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(AppointmentsApi.problemCode(unknown)).isEqualTo("unit-not-found");

        Response byDonor = get(stack, logistics, UNITS + "?donorId=" + UUID.randomUUID());
        assertThat(byDonor.statusCode()).isEqualTo(403);
        assertThat(AppointmentsApi.problemCode(byDonor)).isEqualTo("donor-filter-not-allowed");

        assertAll(Stream.of(EVENTS, INTEGRITY).map(path -> () ->
                assertThat(get(stack, logistics, path).statusCode()).as("GET %s", path).isEqualTo(403)));
    }

    @Test
    void e2e_traceability_aDonorRegisters_theEventIsInTheLedgerWithoutPersonalData_andTheChainIsWhole(
            E2eEnvironment.Stack stack) {
        E2eEnvironment.Stack.Account donor = stack.newDonor();
        Response profile = get(stack, donor.token(), "/api/v1/donors/me");
        assertThat(profile.statusCode()).as("register the donor").isEqualTo(200);
        String donorId = profile.path("id");
        String auditor = stack.newStaff("auditor").token();

        Response page = await().atMost(RECORDED).pollInterval(POLL)
                .until(() -> get(stack, auditor, EVENTS + "?aggregateId=" + donorId), seen -> seen.statusCode() == 200
                        && seen.<List<String>>path("items.eventType").contains("donors.donor.registered"));

        // No email and no Keycloak user: the ledger keeps the ids of the domain only (LOPDP).
        assertThat(page.asString()).doesNotContain(donor.email).doesNotContain(donor.id).doesNotContain("userId");
        Map<String, Object> registered = page.path("items.find { it.eventType == 'donors.donor.registered' }");
        assertThat(registered).containsEntry("producer", "ms-donors").containsEntry("aggregateId", donorId);
        assertThat((String) registered.get("hash")).matches("[0-9a-f]{64}");

        assertChainIsWhole(stack, auditor, ((Number) registered.get("position")).longValue());

        String today = LocalDate.now(AppointmentsApi.ECUADOR).toString();
        Response csv = get(stack, auditor, EXPORT + "?aggregateId=" + donorId + "&from=" + today + "&to=" + today);
        assertThat(csv.statusCode()).isEqualTo(200);
        assertThat(csv.contentType()).startsWith("text/csv");
        assertThat(csv.header("Content-Disposition")).startsWith("attachment");
        assertThat(csv.asString()).contains("previousHash").contains((String) registered.get("hash"));
    }

    /** One call checks a limited number of rows: goes on until the end, and proves that `position` was among them. */
    private static void assertChainIsWhole(E2eEnvironment.Stack stack, String auditor, long position) {
        long from = 1;
        for (;;) {
            Response report = get(stack, auditor, INTEGRITY + "?fromPosition=" + from);
            assertThat(report.statusCode()).as(report.asString()).isEqualTo(200);
            assertThat(report.<Boolean>path("valid")).as("the chain from %s: %s", from, report.asString()).isTrue();
            if (report.<Boolean>path("finished")) {
                assertThat(((Number) report.path("lastPosition")).longValue()).isGreaterThanOrEqualTo(position);
                return;
            }
            from = ((Number) report.path("nextPosition")).longValue();
        }
    }

    private static Response get(E2eEnvironment.Stack stack, String token, String path) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).get(path);
    }
}
