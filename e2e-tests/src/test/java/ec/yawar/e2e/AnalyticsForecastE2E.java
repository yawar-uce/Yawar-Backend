package ec.yawar.e2e;

import static io.restassured.RestAssured.given;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.junit.jupiter.api.Assertions.assertAll;

import io.restassured.http.ContentType;
import io.restassured.response.Response;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.awaitility.core.ConditionTimeoutException;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

/**
 * ms-analytics through the API Gateway (YAW-423): who may use it, and that a training on the fictitious data gives a
 * forecast and a report that says what it is made of.
 *
 * <p>ms-analytics is an optional compose profile ({@code make up PROFILE="platform analytics"}). Without it the route
 * answers 503 and the tests are skipped, unless {@code E2E_REQUIRE_ANALYTICS=true} makes its absence a failure. The
 * training needs the fictitious demand, which {@code make analytics-demo} writes: without it the run ends with
 * {@code NO_DATA} and the test says so. Only the dataset {@code DEMO} is trained: the real one is left as it is.
 */
@ExtendWith(E2eEnvironment.class)
class AnalyticsForecastE2E {

    private static final String BASE = "/api/v1/analytics";
    private static final String DASHBOARD = BASE + "/dashboard";
    private static final String EXPIRY_RISK = BASE + "/expiry-risk";
    private static final String FORECASTS = BASE + "/forecasts?dataset=DEMO";
    private static final String MODELS = BASE + "/models?dataset=DEMO";
    private static final String TRAIN = BASE + "/models/train";
    private static final boolean REQUIRED = "true".equals(System.getenv("E2E_REQUIRE_ANALYTICS"));
    /** After a start the gateway may still be learning where the service is (Eureka); a run without it goes on soon. */
    private static final Duration REACHABLE = Duration.ofSeconds(REQUIRED ? 120 : 10);
    /** Three methods on 32 series of three years: seconds. The rest is the turn in the queue. */
    private static final Duration TRAINED = Duration.ofSeconds(180);
    /** Under the limit of 60 requests a minute per user. */
    private static final Duration POLL = Duration.ofSeconds(2);

    @BeforeAll
    static void requireAnalytics(E2eEnvironment.Stack stack) {
        String auditor = stack.newStaff("auditor").token();
        int[] last = {-1};
        try {
            await().atMost(REACHABLE).pollInterval(POLL).until(() -> {
                last[0] = get(stack, auditor, MODELS).statusCode();
                // Anything but "not there yet" ends the wait: a 401 or a 403 is a failure, not a reason to skip.
                return last[0] != 503;
            });
        } catch (ConditionTimeoutException e) {
            String reason = "ms-analytics is not reachable through the gateway (GET " + MODELS + " answered " + last[0]
                    + "): start the compose profile analytics";
            if (REQUIRED) {
                throw new IllegalStateException(reason, e);
            }
            Assumptions.abort(reason);
        }
        assertThat(last[0]).as("GET %s as auditor", MODELS).isEqualTo(200);
    }

    @Test
    void e2e_analytics_withoutTokenIs401_andEachRoleGetsOnlyItsRoutes(E2eEnvironment.Stack stack) {
        String recruitment = stack.recruitment().token();
        String logistics = stack.newLogistics().token();
        String auditor = stack.newStaff("auditor").token();
        String train = "{\"dataset\":\"DEMO\"}";

        assertAll(
                () -> assertThat(given().baseUri(stack.gateway()).get(DASHBOARD).statusCode()).as("dashboard, no token").isEqualTo(401),
                () -> assertThat(given().baseUri(stack.gateway()).contentType(ContentType.JSON).body(train)
                        .header("Idempotency-Key", UUID.randomUUID().toString()).post(TRAIN).statusCode())
                        .as("train, no token").isEqualTo(401),
                () -> assertThat(get(stack, stack.donorToken, DASHBOARD).statusCode()).as("donor").isEqualTo(403),
                () -> assertThat(get(stack, stack.noDonorToken, FORECASTS).statusCode()).as("no role").isEqualTo(403),
                () -> assertThat(get(stack, recruitment, DASHBOARD).statusCode()).as("recruitment, dashboard").isEqualTo(200),
                () -> assertThat(get(stack, recruitment, EXPIRY_RISK).statusCode()).as("recruitment, expiry risk").isEqualTo(403),
                () -> assertThat(get(stack, logistics, EXPIRY_RISK).statusCode()).as("logistics, expiry risk").isEqualTo(200),
                () -> assertThat(get(stack, auditor, FORECASTS).statusCode()).as("auditor, forecasts").isEqualTo(200),
                () -> assertThat(train(stack, auditor, UUID.randomUUID().toString(), train).statusCode())
                        .as("auditor trains").isEqualTo(403),
                () -> assertThat(train(stack, logistics, UUID.randomUUID().toString(), train).statusCode())
                        .as("logistics trains").isEqualTo(403));
    }

    @Test
    void e2e_analytics_aTrainingOnTheFictitiousData_givesAForecast_andAReportThatSaysSo(E2eEnvironment.Stack stack) {
        String administrator = stack.newStaff("administrator").token();
        String key = UUID.randomUUID().toString();

        Response accepted = train(stack, administrator, key, "{\"dataset\":\"DEMO\"}");
        assertThat(accepted.statusCode()).as("train: %s", accepted.asString()).isEqualTo(202);
        String runId = accepted.path("id");
        assertThat(accepted.<String>path("dataset")).isEqualTo("DEMO");
        assertThat(accepted.header("Location")).endsWith("/models/runs/" + runId);

        // A second click is the same run, not another training.
        Response again = train(stack, administrator, key, "{\"dataset\":\"DEMO\"}");
        assertThat(again.<String>path("id")).as("same key: %s", again.asString()).isEqualTo(runId);

        Response run = await().atMost(TRAINED).pollInterval(POLL).until(
                () -> get(stack, administrator, BASE + "/models/runs/" + runId),
                seen -> seen.statusCode() == 200 && List.of("SUCCEEDED", "FAILED").contains(seen.<String>path("status")));
        assertThat(run.<String>path("status")).as("the run: %s", run.asString()).isEqualTo("SUCCEEDED");
        assertThat(run.<String>path("outcome"))
                .as("NO_DATA means the fictitious demand was not written: make analytics-demo")
                .isIn("PROMOTED", "KEPT_CURRENT");

        Response forecasts = get(stack, administrator, FORECASTS);
        assertThat(forecasts.statusCode()).as("forecasts: %s", forecasts.asString()).isEqualTo(200);
        assertThat(forecasts.<String>path("dataset")).isEqualTo("DEMO");
        assertThat(forecasts.<Integer>path("modelVersion")).as("the current model").isNotNull();
        assertThat(forecasts.<List<Map<String, Object>>>path("items")).as("blood types by components").hasSize(32)
                .anySatisfy(item -> assertThat(item.get("status")).isEqualTo("OK"));

        assertThat(versions(stack, administrator)).as("one current version among all of them")
                .filteredOn(version -> "CURRENT".equals(version.get("status"))).hasSize(1);

        LocalDate today = LocalDate.now(ZoneId.of("America/Guayaquil"));
        String period = "&dataset=DEMO&from=" + today.minusDays(89) + "&to=" + today;
        Response csv = get(stack, administrator, BASE + "/reports?format=csv" + period);
        assertThat(csv.statusCode()).as("the CSV").isEqualTo(200);
        assertThat(csv.contentType()).startsWith("text/csv");
        assertThat(csv.header("Content-Disposition")).startsWith("attachment").contains(".csv");
        assertThat(csv.header("Cache-Control")).contains("no-store");
        assertThat(csv.asString()).startsWith("section,indicator,bloodType,component,weekStart,value");

        Response pdf = get(stack, administrator, BASE + "/reports?format=pdf" + period);
        assertThat(pdf.statusCode()).as("the PDF").isEqualTo(200);
        assertThat(pdf.contentType()).startsWith("application/pdf");
        assertThat(new String(pdf.asByteArray(), 0, 5, StandardCharsets.US_ASCII)).isEqualTo("%PDF-");
    }

    @Test
    void e2e_analytics_aPeriodThatEndsBeforeItStartsIs400_andOneOverAYearToo(E2eEnvironment.Stack stack) {
        String auditor = stack.newStaff("auditor").token();
        LocalDate today = LocalDate.now(ZoneId.of("America/Guayaquil"));

        Response backwards = get(stack, auditor, DASHBOARD + "?from=" + today + "&to=" + today.minusDays(1));
        Response tooLong = get(stack, auditor,
                BASE + "/reports?format=csv&from=" + today.minusDays(400) + "&to=" + today);
        Response noFormat = get(stack, auditor, BASE + "/reports?from=" + today.minusDays(7) + "&to=" + today);

        assertAll(
                () -> assertThat(backwards.statusCode()).as("backwards: %s", backwards.asString()).isEqualTo(400),
                () -> assertThat(backwards.<String>path("type")).endsWith("/invalid-request"),
                () -> assertThat(tooLong.statusCode()).as("too long: %s", tooLong.asString()).isEqualTo(400),
                () -> assertThat(tooLong.contentType()).startsWith("application/problem+json"),
                () -> assertThat(noFormat.statusCode()).as("no format: %s", noFormat.asString()).isEqualTo(400));
    }

    /**
     * Every version of the fictitious dataset. They come in pages, the newest first, and the current one is as old as
     * the last training that improved: in a stack that has trained many times it is not in the first page.
     */
    private static List<Map<String, Object>> versions(E2eEnvironment.Stack stack, String token) {
        List<Map<String, Object>> all = new ArrayList<>();
        int pages = 1;
        for (int page = 0; page < pages; page++) {
            Response answer = get(stack, token, MODELS + "&page=" + page);
            assertThat(answer.statusCode()).as("models, page %s: %s", page, answer.asString()).isEqualTo(200);
            all.addAll(answer.<List<Map<String, Object>>>path("items"));
            pages = answer.<Integer>path("totalPages");
        }
        return all;
    }

    private static Response get(E2eEnvironment.Stack stack, String token, String path) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).get(path);
    }

    private static Response train(E2eEnvironment.Stack stack, String token, String key, String body) {
        return given().baseUri(stack.gateway()).auth().oauth2(token).contentType(ContentType.JSON)
                .header("Idempotency-Key", key).body(body).post(TRAIN);
    }
}
