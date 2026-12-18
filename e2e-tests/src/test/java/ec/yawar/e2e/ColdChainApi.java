package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assumptions.abort;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import io.restassured.specification.RequestSpecification;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;

/** The ms-cold-chain calls of the tests, always through the API Gateway, and the checks that the cold chain is up. */
final class ColdChainApi {

    private final E2eEnvironment.Stack stack;

    ColdChainApi(E2eEnvironment.Stack stack) {
        this.stack = stack;
    }

    private RequestSpecification as(String token) {
        return given().baseUri(stack.gateway()).auth().oauth2(token);
    }

    /**
     * The cold chain is an optional compose profile ({@code coldchain}); the platform-only stack of the other e2e tests
     * does not have it. A reachable MQTT port is the sign that the profile is up. Without it the class is skipped (an
     * assumption, with the reason), unless {@code E2E_REQUIRE_COLDCHAIN=true}, which makes the missing profile a failure:
     * the CI job of the cold chain sets it, so a skipped class can never pass there.
     */
    static ColdChainConfig requireOrSkip() {
        boolean required = "true".equals(System.getenv("E2E_REQUIRE_COLDCHAIN"));
        ColdChainConfig config;
        try {
            config = ColdChainConfig.fromEnvironment();
        } catch (IllegalStateException e) {
            // An environment without the cold-chain credentials (the qa env file, a platform-only run) is "not there" too.
            throw unavailable(required, e.getMessage(), e);
        }
        try (Socket socket = new Socket()) {
            socket.connect(new InetSocketAddress(config.mqttHost(), config.mqttPort()), 2_000);
        } catch (IOException e) {
            throw unavailable(required, "the MQTT broker " + config.mqttUrl() + " is not reachable: start the compose "
                    + "profile coldchain (make up PROFILE=\"platform coldchain\")", e);
        }
        return config;
    }

    /** Fails when the cold chain is required, skips the class (an aborted assumption with the reason) otherwise. */
    private static RuntimeException unavailable(boolean required, String reason, Throwable cause) {
        if (required) {
            return new IllegalStateException("E2E_REQUIRE_COLDCHAIN=true but " + reason, cause);
        }
        return abort("Cold-chain e2e skipped: " + reason);
    }

    /** The gateway answers 401/503 until it routes to ms-cold-chain: wait for three 200 in a row. */
    void awaitReachable(String token) {
        int[] successes = {0};
        await().atMost(Duration.ofSeconds(150)).pollInterval(Duration.ofSeconds(2)).pollInSameThread()
                .alias("GET /api/v1/fridges through the gateway answers 200").until(() -> {
                    int status;
                    try {
                        status = as(token).queryParam("size", 1).get("/api/v1/fridges").statusCode();
                    } catch (RuntimeException e) {
                        status = -1;
                    }
                    successes[0] = status == 200 ? successes[0] + 1 : 0;
                    return successes[0] >= 3;
                });
    }

    /** The label of a fridge of the tests: unique per call, it is what mails and events are searched by. */
    static String uniqueLabel(String what) {
        return "E2E " + what + " " + UUID.randomUUID().toString().substring(0, 8);
    }

    Response register(String token, String label, String component, Double tempMin, Double tempMax) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("component", component);
        body.put("label", label);
        body.put("locationId", UUID.randomUUID().toString());
        if (tempMin != null) {
            body.put("tempMin", tempMin);
            body.put("tempMax", tempMax);
        }
        return as(token).contentType(ContentType.JSON).header("Idempotency-Key", UUID.randomUUID().toString())
                .body(body).post("/api/v1/fridges");
    }

    /** Registers a fridge with the default range of its component; fails the test unless the answer is 201. */
    String registerFridge(String token, String label, String component) {
        Response res = register(token, label, component, null, null);
        assertThat(res.statusCode()).as("register fridge: %s", res.asString()).isEqualTo(201);
        assertThat(res.header("Location")).endsWith("/" + res.path("id"));
        return res.path("id");
    }

    Response list(String token, String status) {
        RequestSpecification request = as(token).queryParam("size", 50);
        return status == null ? request.get("/api/v1/fridges") : request.queryParam("status", status).get("/api/v1/fridges");
    }

    Response summary(String token) {
        return as(token).get("/api/v1/fridges/summary");
    }

    Response fridge(String token, String id) {
        return as(token).get("/api/v1/fridges/" + id);
    }

    Response readings(String token, String id, Instant from, Instant to) {
        return as(token).queryParam("from", from.toString()).queryParam("to", to.toString()).queryParam("size", 50)
                .get("/api/v1/fridges/" + id + "/readings");
    }

    Response excursions(String token, String id) {
        return as(token).queryParam("size", 50).get("/api/v1/fridges/" + id + "/excursions");
    }
}
