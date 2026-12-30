package ec.yawar.analytics.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code POST /api/v1/analytics/models/train} and {@code GET …/models/runs/{id}} as docs/openapi/ms-analytics.yaml
 * describes them, on real ClickHouse and RabbitMQ: the request is accepted, queued, taken and trained.
 */
class TrainingApiIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String TRAIN = "/api/v1/analytics/models/train";
    private static final String RUNS = "/api/v1/analytics/models/runs/";

    @Autowired DemoDataService demoData;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
    }

    /**
     * A run that is still in the queue, or half done, would be written after the next test empties the tables: every
     * test ends when its trainings have ended.
     */
    @AfterEach
    void theTrainingsEnd() {
        eventually(PATIENCE, () -> assertThat(clickHouse.query(
                "SELECT count() AS pending FROM training_runs FINAL WHERE status IN ('QUEUED', 'RUNNING')", Map.of())
                .getFirst().path("pending").asLong()).as("trainings that have not ended").isZero());
    }

    private MockHttpServletResponse ask(MockHttpServletRequestBuilder request, String role) throws Exception {
        return mvc.perform(request.with(role(role))).andReturn().getResponse();
    }

    private static MockHttpServletRequestBuilder train(String key, String body) {
        MockHttpServletRequestBuilder request = post(TRAIN);
        if (key != null) {
            request = request.header("Idempotency-Key", key);
        }
        return body == null ? request : request.contentType(MediaType.APPLICATION_JSON).content(body);
    }

    private JsonNode accepted(String key, String body) throws Exception {
        MockHttpServletResponse response = ask(train(key, body), "administrator");
        assertThat(response.getStatus()).as("POST train with " + key).isEqualTo(202);
        return JSON.readTree(response.getContentAsString());
    }

    private JsonNode run(String id) throws Exception {
        MockHttpServletResponse response = ask(get(RUNS + id), "administrator");
        assertThat(response.getStatus()).as("GET run " + id).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    private void assertProblem(MockHttpServletResponse response, int status, String code, String title, String detail,
            String instance, String more) throws Exception {
        assertThat(response.getStatus()).isEqualTo(status);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/%s", "title": "%s", "status": %d, "detail": "%s",
                 "instance": "%s"%s}
                """.formatted(code, title, status, detail, instance, more)));
    }

    private long runsWritten() {
        return clickHouse.query("SELECT count() AS n FROM training_runs FINAL", Map.of()).getFirst().path("n").asLong();
    }

    @Test
    void aTrainingIsAcceptedAtOnceQueuedAndThenItRuns() throws Exception {
        demoData.generate();

        MockHttpServletResponse response = ask(train("demo-key-0001", "{\"dataset\": \"DEMO\"}"), "administrator");

        assertThat(response.getStatus()).isEqualTo(202);
        JsonNode queued = JSON.readTree(response.getContentAsString());
        String id = queued.path("id").asString();
        assertThat(response.getHeader("Location")).isEqualTo(RUNS + id);
        assertThat(queued).isEqualTo(JSON.readTree("""
                {"id": "%s", "dataset": "DEMO", "trigger": "MANUAL", "status": "QUEUED",
                 "requestedAt": "2090-03-04T15:00:00Z", "startedAt": null, "finishedAt": null, "outcome": null,
                 "modelVersion": null, "errorCode": null}
                """.formatted(id)));

        eventually(PATIENCE, () -> {
            try {
                assertThat(run(id).path("status").asString()).isEqualTo("SUCCEEDED");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        assertThat(run(id)).isEqualTo(JSON.readTree("""
                {"id": "%s", "dataset": "DEMO", "trigger": "MANUAL", "status": "SUCCEEDED",
                 "requestedAt": "2090-03-04T15:00:00Z", "startedAt": "2090-03-04T15:00:00Z",
                 "finishedAt": "2090-03-04T15:00:00Z", "outcome": "PROMOTED", "modelVersion": 1, "errorCode": null}
                """.formatted(id)));
    }

    @Test
    void theSameKeyAndBodyIsTheSameRunAndAnotherKeyIsAnotherOne() throws Exception {
        String first = accepted("same-key-0001", "{\"dataset\": \"REAL\"}").path("id").asString();
        String again = accepted("same-key-0001", "{\"dataset\": \"REAL\"}").path("id").asString();
        String other = accepted("other-key-0001", "{\"dataset\": \"REAL\"}").path("id").asString();

        assertThat(first).isNotEmpty();
        assertThat(again).isEqualTo(first);
        assertThat(other).isNotEqualTo(first);
        assertThat(runsWritten()).isEqualTo(2);
    }

    @Test
    void withoutDatasetItIsTheRealOneAndWithoutHistoryTheRunEndsWithNoData() throws Exception {
        JsonNode queued = accepted("real-key-0001", "{}");

        assertThat(queued.path("dataset").asString()).isEqualTo("REAL");
        String id = queued.path("id").asString();
        eventually(PATIENCE, () -> {
            try {
                assertThat(run(id).path("outcome").asString()).isEqualTo("NO_DATA");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        assertThat(run(id).path("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(run(id).path("modelVersion").isNull()).isTrue();
    }

    @Test
    void theSameKeyWithAnotherBodyIsRefused() throws Exception {
        accepted("reused-key-0001", "{\"dataset\": \"REAL\"}");

        assertProblem(ask(train("reused-key-0001", "{\"dataset\": \"DEMO\"}"), "administrator"), 422,
                "idempotency-key-reused", "Clave de idempotencia ya usada",
                "Esa clave ya se usó para una solicitud con otros datos.", TRAIN, "");
        assertThat(runsWritten()).isEqualTo(1);
    }

    @Test
    void theKeyIsRequired() throws Exception {
        for (String key : new String[] {null, "", "   "}) {
            assertProblem(ask(train(key, "{}"), "administrator"), 400, "idempotency-key-required",
                    "Falta Idempotency-Key", "Envía en Idempotency-Key una clave única para esta solicitud.", TRAIN, "");
        }
        assertThat(runsWritten()).isZero();
    }

    @Test
    void theKeyHasEightToSixtyFourLettersDigitsOrItsFourSigns() throws Exception {
        for (String key : List.of("short-7", "with space 01", "ñandú-clave-01", "a".repeat(65), "semi;colon-01")) {
            assertProblem(ask(train(key, "{}"), "administrator"), 400, "idempotency-key-invalid",
                    "Idempotency-Key no válida", "La clave debe tener de 8 a 64 letras, dígitos o los signos . _ : -",
                    TRAIN, "");
        }
        assertThat(runsWritten()).isZero();
        for (String key : List.of("exactly8", "a".repeat(64), "A.b_c:d-9")) {
            assertThat(ask(train(key, "{}"), "administrator").getStatus()).as(key).isEqualTo(202);
        }
    }

    @Test
    void aDatasetThatIsNoneIsNamedAndNothingIsQueued() throws Exception {
        for (String body : List.of("{\"dataset\": \"TEST\"}", "{\"dataset\": 7}", "{\"dataset\": null}", "[]")) {
            assertProblem(ask(train("bad-body-0001", body), "administrator"), 400, "invalid-request", "Datos no válidos",
                    "Revisa los datos enviados.", TRAIN, ", \"fields\": [\"dataset\"]");
        }
        assertThat(runsWritten()).isZero();
    }

    @Test
    void aBodyThatIsNotThereOrIsNotJsonIsInvalid() throws Exception {
        assertProblem(ask(train("no-body-0001", null).contentType(MediaType.APPLICATION_JSON), "administrator"), 400,
                "invalid-request", "Datos no válidos", "Revisa los datos enviados.", TRAIN, "");
        assertProblem(ask(train("no-json-0001", "{dataset"), "administrator"), 400, "invalid-request",
                "Datos no válidos", "Revisa los datos enviados.", TRAIN, "");
        assertThat(runsWritten()).isZero();
    }

    @Test
    void onlyAnAdministratorTrainsAndReadsRuns() throws Exception {
        String id = accepted("roles-key-0001", "{}").path("id").asString();

        assertThat(ask(get(RUNS + id), "administrator").getStatus()).isEqualTo(200);
        for (String role : List.of("recruitment", "logistics", "auditor", "donor", "hospital", "agent")) {
            MockHttpServletResponse refused = ask(train("roles-key-0002", "{}"), role);
            assertThat(refused.getStatus()).as(role + " trains").isEqualTo(403);
            assertThat(refused.getContentAsString()).as(role).isEmpty();
            assertThat(ask(get(RUNS + id), role).getStatus()).as(role + " reads a run").isEqualTo(403);
        }
        assertThat(mvc.perform(train("roles-key-0003", "{}")).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(mvc.perform(get(RUNS + id)).andReturn().getResponse().getStatus()).isEqualTo(401);
        assertThat(runsWritten()).isEqualTo(1);
    }

    @Test
    void aRunNobodyAskedForIsNotFound() throws Exception {
        String unknown = "4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f";

        assertProblem(ask(get(RUNS + unknown), "administrator"), 404, "training-run-not-found",
                "Entrenamiento no encontrado", "No encontramos ese entrenamiento.", RUNS + unknown, "");
    }

    @Test
    void anIdThatIsNotAnIdIsInvalid() throws Exception {
        assertProblem(ask(get(RUNS + "not-an-id"), "administrator"), 400, "invalid-request", "Datos no válidos",
                "Revisa los datos enviados.", RUNS + "not-an-id", ", \"fields\": [\"id\"]");
    }

    @Test
    void withoutClickHouseNothingIsAcceptedAndItSaysWhenToComeBack() throws Exception {
        String id = accepted("cut-key-0001", "{}").path("id").asString();
        eventually(PATIENCE, () -> {
            try {
                assertThat(run(id).path("status").asString()).isEqualTo("SUCCEEDED");
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        LINE.cut();

        MockHttpServletResponse refused = ask(train("cut-key-0002", "{}"), "administrator");
        MockHttpServletResponse read = ask(get(RUNS + id), "administrator");

        assertProblem(refused, 503, "analytics-unavailable", "Indicadores no disponibles",
                "No pudimos consultar los indicadores. Intenta de nuevo en unos segundos.", TRAIN, "");
        assertThat(refused.getHeader("Retry-After")).isEqualTo("5");
        assertThat(read.getStatus()).isEqualTo(503);

        LINE.restore();
        eventually(PATIENCE, () -> {
            try {
                assertThat(ask(train("cut-key-0002", "{}"), "administrator").getStatus()).isEqualTo(202);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }
}
