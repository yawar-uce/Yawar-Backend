package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * Who may use the cold chain (ADR-049: role logistics only, at the gateway and again in the service): no token is 401,
 * a donor, a recruitment user and a user without roles are 403, a logistics user gets through (so the 403s are the roles,
 * not a broken route). Every cold-chain endpoint is tried, reads and the registration.
 */
@ExtendWith(E2eEnvironment.class)
class ColdChainAccessE2E {

    private static ColdChainApi api;

    @BeforeAll
    static void requireColdChain(E2eEnvironment.Stack stack) {
        ColdChainApi.requireOrSkip();
        api = new ColdChainApi(stack);
        api.awaitReachable(stack.newLogistics().token());
    }

    /** One call per endpoint; the token may be null (no Authorization header). */
    private record Call(String name, String method, String path) {
    }

    private static List<Call> endpoints() {
        String id = UUID.randomUUID().toString();
        return List.of(
                new Call("list fridges", "GET", "/api/v1/fridges"),
                new Call("register a fridge", "POST", "/api/v1/fridges"),
                new Call("summary", "GET", "/api/v1/fridges/summary"),
                new Call("one fridge", "GET", "/api/v1/fridges/" + id),
                new Call("readings", "GET", "/api/v1/fridges/" + id + "/readings"),
                new Call("excursions", "GET", "/api/v1/fridges/" + id + "/excursions"));
    }

    private static Response call(E2eEnvironment.Stack stack, Call call, String token) {
        RequestSpecification request = given().baseUri(stack.gateway());
        if (token != null) {
            request = request.auth().oauth2(token);
        }
        if (call.method().equals("POST")) {
            return request.contentType(ContentType.JSON).header("Idempotency-Key", UUID.randomUUID().toString())
                    .body(Map.of("component", "RED_CELLS", "label", ColdChainApi.uniqueLabel("denied"),
                            "locationId", UUID.randomUUID().toString()))
                    .post(call.path());
        }
        return request.get(call.path());
    }

    @Test
    void e2e_coldchain_withoutToken_everyEndpointReturns401(E2eEnvironment.Stack stack) {
        assertAll(endpoints().stream().map(c -> () -> {
            Response res = call(stack, c, null);
            assertThat(res.statusCode()).as("%s %s without a token", c.method(), c.path()).isEqualTo(401);
            assertThat(res.header("WWW-Authenticate")).as("WWW-Authenticate").startsWith("Bearer");
        }));
    }

    @Test
    void e2e_coldchain_donorToken_everyEndpointReturns403(E2eEnvironment.Stack stack) {
        String donor = stack.newDonor().token();
        assertAll(endpoints().stream().map(c -> () ->
                assertThat(call(stack, c, donor).statusCode()).as("%s %s as a donor", c.method(), c.path()).isEqualTo(403)));
    }

    @Test
    void e2e_coldchain_otherRoles_everyEndpointReturns403(E2eEnvironment.Stack stack) {
        // Staff of another service (recruitment) and a valid login without any realm role: not logistics, not allowed.
        List<String> tokens = List.of(stack.recruitment().token(), stack.noDonorToken);
        assertAll(tokens.stream().flatMap(token -> endpoints().stream().map(c -> () ->
                assertThat(call(stack, c, token).statusCode()).as("%s %s as another role", c.method(), c.path())
                        .isEqualTo(403))));
    }

    @Test
    void e2e_coldchain_donorCannotRegisterAFridge_noFridgeIsCreated(E2eEnvironment.Stack stack) {
        String label = ColdChainApi.uniqueLabel("denied");
        Response denied = given().baseUri(stack.gateway()).auth().oauth2(stack.newDonor().token())
                .contentType(ContentType.JSON).header("Idempotency-Key", UUID.randomUUID().toString())
                .body(Map.of("component", "PLASMA", "label", label, "locationId", UUID.randomUUID().toString()))
                .post("/api/v1/fridges");
        assertThat(denied.statusCode()).isEqualTo(403);
        String logistics = stack.newLogistics().token();
        List<String> labels = api.list(logistics, null).path("items.label");
        assertThat(labels).doesNotContain(label);
    }

    @Test
    void e2e_coldchain_logisticsToken_getsThrough_andAnUnknownFridgeIsA404Problem(E2eEnvironment.Stack stack) {
        String logistics = stack.newLogistics().token();
        assertThat(api.list(logistics, null).statusCode()).isEqualTo(200);
        assertThat(api.summary(logistics).statusCode()).isEqualTo(200);
        Response unknown = api.fridge(logistics, UUID.randomUUID().toString());
        assertThat(unknown.statusCode()).isEqualTo(404);
        assertThat(unknown.contentType()).startsWith("application/problem+json");
        assertThat((String) unknown.path("type")).endsWith("/fridge-not-found");
    }
}
