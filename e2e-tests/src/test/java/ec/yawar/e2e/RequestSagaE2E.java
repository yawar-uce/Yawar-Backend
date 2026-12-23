package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * The saga between ms-distribution and ms-inventory, through the API Gateway (YAW-370): a request is stored by
 * ms-distribution, which asks ms-inventory for the units over RabbitMQ, and the answer of ms-inventory closes it. The
 * smallest request that proves the round trip is one that cannot be served: it ends REJECTED with
 * {@code INSUFFICIENT_STOCK}, a reason only ms-inventory gives (without its answer the request stays PENDING and ends in
 * {@code SAGA_TIMEOUT} minutes later). Nothing is reserved, so the test leaves no unit held.
 *
 * <p>Both services are optional compose profiles ({@code make up PROFILE="platform inventory distribution"}). Without
 * them their routes answer 503 and the test is skipped, unless {@code E2E_REQUIRE_SAGA=true} makes their absence a
 * failure (the qa deployment sets it).
 */
@ExtendWith(E2eEnvironment.class)
class RequestSagaE2E {

    private static final String REQUESTS = "/api/v1/requests";
    private static final String STOCK_SUMMARY = "/api/v1/stock/summary";
    /** A hospital of deploy/ad/users.csv, in the default list of ms-distribution (yawar.distribution.hospitals). */
    private static final String HOSPITAL = "quito-hcam";
    /** After a deployment the gateway may still be learning where the two services are (Eureka). */
    private static final Duration REACHABLE = Duration.ofSeconds(120);
    /** The dispatcher runs every 500 ms and the answer is one message each way; far below the saga timeout (5 min). */
    private static final Duration ANSWERED = Duration.ofSeconds(90);
    /** Under the limit of 60 requests a minute per user. */
    private static final Duration POLL = Duration.ofSeconds(2);

    @BeforeAll
    static void requireBothServices(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        int[] last = {-1, -1};
        try {
            await().atMost(REACHABLE).pollInterval(POLL).until(() -> {
                last[0] = get(stack, logistics, REQUESTS + "?size=1").statusCode();
                last[1] = get(stack, logistics, STOCK_SUMMARY).statusCode();
                // Anything but "not there yet" ends the wait: a 401 or a 403 is a failure, not a reason to skip.
                return last[0] != 503 && last[1] != 503;
            });
        } catch (org.awaitility.core.ConditionTimeoutException e) {
            String reason = "ms-distribution and ms-inventory are not both reachable through the gateway (GET " + REQUESTS
                    + " answered " + last[0] + ", GET " + STOCK_SUMMARY + " answered " + last[1]
                    + "): start the compose profiles inventory and distribution";
            if ("true".equals(System.getenv("E2E_REQUIRE_SAGA"))) {
                throw new IllegalStateException(reason, e);
            }
            Assumptions.abort(reason);
        }
        assertThat(last).as("GET %s and GET %s as logistics", REQUESTS, STOCK_SUMMARY).containsExactly(200, 200);
    }

    @Test
    void e2e_saga_requestThatCannotBeServed_isRejectedByInventoryWithInsufficientStock(E2eEnvironment.Stack stack) {
        E2eEnvironment.Stack.Account logistics = stack.newLogistics();
        // Platelets are never in stock here: every unit is born WHOLE_BLOOD from a donation. 50 is the largest order.
        String order = "{\"hospitalCode\":\"" + HOSPITAL + "\",\"bloodType\":\"AB_NEG\",\"component\":\"PLATELETS\","
                + "\"quantity\":50,\"priority\":\"ROUTINE\"}";

        Response created = given().baseUri(stack.gateway()).auth().oauth2(logistics.token())
                .contentType(ContentType.JSON).header("Idempotency-Key", UUID.randomUUID().toString()).body(order)
                .post(REQUESTS);

        assertThat(created.statusCode()).as("POST %s as logistics: %s", REQUESTS, created.asString()).isEqualTo(202);
        assertThat((String) created.path("status")).isEqualTo("PENDING");
        assertThat((String) created.path("hospitalCode")).isEqualTo(HOSPITAL);
        String id = created.path("id");
        assertThat(created.header("Location")).isEqualTo(REQUESTS + "/" + id);

        Response answered = await().atMost(ANSWERED).pollInterval(POLL)
                .until(() -> get(stack, logistics.token(), REQUESTS + "/" + id),
                        seen -> seen.statusCode() == 200 && !"PENDING".equals(seen.path("status")));

        assertThat((String) answered.path("status")).as("the request after the answer: %s", answered.asString())
                .isEqualTo("REJECTED");
        assertThat((String) answered.path("statusReason")).isEqualTo("INSUFFICIENT_STOCK");
        assertThat(answered.<List<Object>>path("units")).isEmpty();

        List<String> timeline = get(stack, logistics.token(), REQUESTS + "/" + id + "/history").path("items.to");
        assertThat(timeline).containsExactly("PENDING", "REJECTED");
    }

    private static Response get(E2eEnvironment.Stack stack, String token, String path) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).get(path);
    }
}
