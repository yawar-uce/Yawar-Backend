package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Who may use the inventory through the API Gateway (docs/openapi/ms-inventory.yaml): no token is 401; a donor, a
 * recruitment user and a user without roles are 403 on every endpoint; a logistics user reads stock, units and
 * thresholds but cannot replace the thresholds (administrator only).
 *
 * <p>ms-inventory is an optional compose profile ({@code make up PROFILE="platform inventory"}). Without it the route
 * answers 503 and these tests are skipped, unless {@code E2E_REQUIRE_INVENTORY=true} makes its absence a failure.
 */
@ExtendWith(E2eEnvironment.class)
class InventoryAccessE2E {

    private static final String STOCK = "/api/v1/stock";
    private static final String UNITS = "/api/v1/units";
    private static final String THRESHOLDS = "/api/v1/thresholds";

    @BeforeAll
    static void requireInventory(E2eEnvironment.Stack stack) {
        int status = given().baseUri(stack.gateway()).auth().oauth2(stack.newLogistics().token())
                .get(STOCK + "/summary").statusCode();
        if (status == 200) {
            return;
        }
        String reason = "ms-inventory is not reachable through the gateway (GET " + STOCK + "/summary answered "
                + status + "): start the compose profile inventory";
        if ("true".equals(System.getenv("E2E_REQUIRE_INVENTORY"))) {
            throw new IllegalStateException(reason);
        }
        Assumptions.abort(reason);
    }

    private record Call(String method, String path, String body) {
    }

    private static List<Call> endpoints() {
        String id = UUID.randomUUID().toString();
        return List.of(
                new Call("GET", STOCK, null),
                new Call("GET", STOCK + "/summary", null),
                new Call("GET", UNITS, null),
                new Call("GET", UNITS + "/" + id, null),
                new Call("PATCH", UNITS + "/" + id + "/state", "{\"status\":\"QUARANTINE\"}"),
                new Call("POST", UNITS + "/" + id + "/release", "{}"),
                new Call("GET", THRESHOLDS, null),
                new Call("PUT", THRESHOLDS, "{\"defaultMinimum\":5,\"rules\":[]}"));
    }

    private static Response call(E2eEnvironment.Stack stack, Call call, String token) {
        RequestSpecification request = given().baseUri(stack.gateway());
        if (token != null) {
            request = request.auth().oauth2(token);
        }
        if (call.body() != null) {
            request = request.contentType(ContentType.JSON).header("If-Match", "\"0\"").body(call.body());
        }
        return request.request(call.method(), call.path());
    }

    @Test
    void e2e_inventory_withoutToken_everyEndpointReturns401(E2eEnvironment.Stack stack) {
        assertAll(endpoints().stream().map(c -> () ->
                assertThat(call(stack, c, null).statusCode()).as("%s %s without a token", c.method(), c.path())
                        .isEqualTo(401)));
    }

    @Test
    void e2e_inventory_donorRecruitmentAndNoRole_everyEndpointReturns403(E2eEnvironment.Stack stack) {
        List<String> tokens = List.of(stack.newDonor().token(), stack.recruitment().token(), stack.noDonorToken);
        assertAll(tokens.stream().flatMap(token -> endpoints().stream().map(c -> () ->
                assertThat(call(stack, c, token).statusCode()).as("%s %s as a role without access", c.method(), c.path())
                        .isEqualTo(403))));
    }

    @Test
    void e2e_inventory_logistics_readsStockUnitsAndThresholds(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        for (String path : List.of(STOCK, STOCK + "/summary", UNITS + "?page=0&size=5", THRESHOLDS)) {
            assertThat(given().baseUri(stack.gateway()).auth().oauth2(logistics).get(path).statusCode())
                    .as("GET %s as logistics", path).isEqualTo(200);
        }
        Response thresholds = given().baseUri(stack.gateway()).auth().oauth2(logistics).get(THRESHOLDS);
        assertThat(thresholds.header("ETag")).as("ETag of the thresholds").matches("\"\\d+\"");
    }

    @Test
    void e2e_inventory_logistics_cannotReplaceTheThresholds(E2eEnvironment.Stack stack) {
        Call replace = new Call("PUT", THRESHOLDS, "{\"defaultMinimum\":0,\"rules\":[]}");
        assertThat(call(stack, replace, stack.newLogistics().token()).statusCode()).isEqualTo(403);
    }

    @Test
    void e2e_inventory_unknownUnit_isA404Problem_andABadPageSizeA400(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        Response unknown = given().baseUri(stack.gateway()).auth().oauth2(logistics)
                .get(UNITS + "/" + UUID.randomUUID());
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.contentType()).startsWith("application/problem+json");
        assertThat((String) unknown.path("type")).endsWith("/unit-not-found");

        Response badSize = given().baseUri(stack.gateway()).auth().oauth2(logistics).get(UNITS + "?size=500");
        assertThat(badSize.statusCode()).isEqualTo(400);
        assertThat((String) badSize.path("type")).endsWith("/invalid-request");
    }
}
