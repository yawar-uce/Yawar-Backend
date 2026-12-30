package ec.yawar.analytics.interfaces.rest;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.application.demo.DemoDataService;
import ec.yawar.analytics.application.indicators.DemandForecast;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.application.model.TrainingService;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import java.io.IOException;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/v1/analytics/forecasts} and {@code GET …/models} as docs/openapi/ms-analytics.yaml describes them,
 * on real ClickHouse. Now is Saturday 4 March 2090: the last whole week is that of Monday 20 February, and the
 * fictitious demand has 156 weeks up to it.
 */
class ForecastsApiIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String FORECASTS = "/api/v1/analytics/forecasts";
    private static final String MODELS = "/api/v1/analytics/models";

    @Autowired DemoDataService demoData;
    @Autowired TrainingService training;
    @Autowired RunStore runs;
    @Autowired DemandForecast demandForecast;

    @BeforeEach
    void nothingYet() {
        History.clear(clickHouse);
    }

    /** Trains the fictitious dataset here and now, without the queue. */
    private UUID trainTheDemoModel() {
        UUID id = UUID.randomUUID();
        runs.save(TrainingRun.queued(id, Dataset.DEMO, Trigger.MANUAL, NOW));
        assertThat(training.run(id)).isTrue();
        assertThat(runs.find(id)).map(TrainingRun::status).contains(TrainingRun.Status.SUCCEEDED);
        return id;
    }

    private MockHttpServletResponse ask(MockHttpServletRequestBuilder request, String role) throws Exception {
        return mvc.perform(request.with(role(role))).andReturn().getResponse();
    }

    private JsonNode answer(String path) throws Exception {
        MockHttpServletResponse response = ask(get(path), "logistics");
        assertThat(response.getStatus()).as("GET " + path).isEqualTo(200);
        return JSON.readTree(response.getContentAsString());
    }

    private void assertInvalid(String path, String... fields) throws Exception {
        MockHttpServletResponse response = ask(get(path), "logistics");
        assertThat(response.getStatus()).as("GET " + path).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        JsonNode problem = JSON.readTree(response.getContentAsString());
        assertThat(problem.path("type").asString()).isEqualTo("https://yawar.ec/problems/invalid-request");
        assertThat(problem.path("title").asString()).isEqualTo("Datos no válidos");
        assertThat(problem.path("detail").asString()).isEqualTo("Revisa los datos enviados.");
        assertThat(problem.path("fields")).as("fields of " + path).extracting(JsonNode::asString)
                .containsExactly(fields);
    }

    @SuppressWarnings("unchecked")
    private static Map<String, Object> schemas() throws IOException {
        try (Reader reader = Files.newBufferedReader(Path.of("..", "docs", "openapi", "ms-analytics.yaml"))) {
            Map<String, Object> document = new Yaml().load(reader);
            return (Map<String, Object>) ((Map<String, Object>) document.get("components")).get("schemas");
        }
    }

    @SuppressWarnings("unchecked")
    private static void assertMembers(JsonNode answer, Map<String, Object> schemas, String schema) {
        Map<String, Object> properties = (Map<String, Object>) ((Map<String, Object>) schemas.get(schema)).get("properties");
        assertThat(new TreeSet<>(answer.propertyNames())).as(schema).isNotEmpty()
                .isEqualTo(new TreeSet<>(properties.keySet()));
    }

    @Test
    void beforeTheFirstTrainingEveryForecastSaysThereAreNotEnoughData() throws Exception {
        JsonNode list = answer(FORECASTS);

        assertThat(list.path("dataset").asString()).isEqualTo("REAL");
        assertThat(list.path("period")).isEqualTo(JSON.readTree("{\"from\": \"2090-02-27\", \"to\": \"2090-03-26\"}"));
        assertThat(list.path("modelVersion").isNull()).isTrue();
        assertThat(list.path("trainedAt").isNull()).isTrue();
        assertThat(list.path("updatedAt").isNull()).isTrue();
        assertThat(list.path("dataSince").isNull()).isTrue();
        assertThat(list.path("items")).hasSize(32);
        assertThat(list.path("items").get(0)).isEqualTo(JSON.readTree("""
                {"bloodType": "O_NEG", "component": "WHOLE_BLOOD", "status": "INSUFFICIENT_DATA", "method": null,
                 "shortHistory": true, "weeksUsed": 0, "weeks": [], "mape": null, "mapeSkippedWeeks": 0, "wape": null,
                 "intervalCoverage": null, "history": [], "baseline": null}
                """));
        assertThat(list.path("items")).allSatisfy(item ->
                assertThat(item.path("status").asString()).isEqualTo("INSUFFICIENT_DATA"));
    }

    @Test
    void afterATrainingTheForecastsAreThoseOfTheCurrentModel() throws Exception {
        demoData.generate();
        trainTheDemoModel();

        JsonNode list = answer(FORECASTS + "?dataset=DEMO");

        assertThat(list.path("dataset").asString()).isEqualTo("DEMO");
        assertThat(list.path("modelVersion").asInt()).isEqualTo(1);
        assertThat(list.path("trainedAt").asString()).isEqualTo("2090-03-04T15:00:00Z");
        assertThat(list.path("period")).isEqualTo(JSON.readTree("{\"from\": \"2090-02-27\", \"to\": \"2090-03-26\"}"));
        assertThat(list.path("dataSince").asString()).as("the first week of the fictitious demand")
                .isEqualTo("2087-03-03T05:00:00Z");
        assertThat(list.path("items")).hasSize(32);
        assertThat(list.path("items")).allSatisfy(item -> {
            assertThat(item.path("status").asString()).isEqualTo("OK");
            assertThat(item.path("method").asString()).isIn("MOVING_AVERAGE", "HOLT", "HOLT_WINTERS");
            assertThat(item.path("shortHistory").asBoolean()).isFalse();
            assertThat(item.path("weeksUsed").asInt()).isEqualTo(156);
            assertThat(item.path("weeks")).hasSize(4);
            assertThat(item.path("weeks")).extracting(week -> week.path("weekStart").asString())
                    .containsExactly("2090-02-27", "2090-03-06", "2090-03-13", "2090-03-20");
            assertThat(item.path("weeks")).allSatisfy(week -> {
                assertThat(week.path("low").asDouble()).isBetween(0.0, week.path("demand").asDouble());
                assertThat(week.path("high").asDouble()).isGreaterThanOrEqualTo(week.path("demand").asDouble());
            });
            assertThat(item.path("history")).hasSize(26);
            assertThat(item.path("history").get(0).path("weekStart").asString()).isEqualTo("2089-08-29");
            assertThat(item.path("history").get(25).path("weekStart").asString()).isEqualTo("2090-02-20");
            assertThat(item.path("history").get(25).path("units").isIntegralNumber()).isTrue();
            assertThat(item.path("intervalCoverage").asDouble()).isBetween(0.0, 1.0);
            assertThat(item.path("baseline").isNull()).as("no baseline exactly for the moving average")
                    .isEqualTo(item.path("method").asString().equals("MOVING_AVERAGE"));
        });
        JsonNode real = answer(FORECASTS);
        assertThat(real.path("modelVersion").isNull()).as("the real dataset has no model").isTrue();
        assertThat(real.path("items")).hasSize(32);
        assertThat(real.path("items").get(5).path("status").asString()).isEqualTo("INSUFFICIENT_DATA");
    }

    @Test
    void theForecastsHaveExactlyTheMembersOfTheContract() throws Exception {
        demoData.generate();
        trainTheDemoModel();
        Map<String, Object> schemas = schemas();

        JsonNode list = answer(FORECASTS + "?dataset=DEMO");

        assertMembers(list, schemas, "ForecastList");
        assertMembers(list.path("period"), schemas, "Period");
        assertThat(list.path("items")).hasSize(32);
        for (JsonNode item : list.path("items")) {
            assertMembers(item, schemas, "Forecast");
            assertMembers(item.path("weeks").get(0), schemas, "ForecastWeek");
            assertMembers(item.path("history").get(0), schemas, "WeekUnits");
            if (!item.path("baseline").isNull()) {
                assertMembers(item.path("baseline"), schemas, "BaselineErrors");
            }
        }
        assertThat(list.path("items")).as("some series beats the moving average")
                .anySatisfy(item -> assertThat(item.path("baseline").isNull()).isFalse());
    }

    @Test
    void theForecastsCanBeNarrowedToABloodTypeAndAComponent() throws Exception {
        demoData.generate();
        trainTheDemoModel();

        assertThat(answer(FORECASTS + "?dataset=DEMO&bloodType=O_POS").path("items"))
                .extracting(item -> item.path("bloodType").asString() + "/" + item.path("component").asString())
                .containsExactly("O_POS/WHOLE_BLOOD", "O_POS/RBC", "O_POS/PLASMA", "O_POS/PLATELETS");
        assertThat(answer(FORECASTS + "?dataset=DEMO&component=PLATELETS").path("items")).hasSize(8);
        assertThat(answer(FORECASTS + "?dataset=DEMO&bloodType=AB_NEG&component=PLASMA").path("items"))
                .extracting(item -> item.path("bloodType").asString() + "/" + item.path("status").asString())
                .containsExactly("AB_NEG/OK");
    }

    @Test
    void theVersionsOfTheModelComeTheNewestFirstWithTheirErrors() throws Exception {
        demoData.generate();
        UUID first = trainTheDemoModel();
        moveClockTo(NOW.plusSeconds(60));
        UUID second = trainTheDemoModel();
        Map<String, Object> schemas = schemas();

        JsonNode page = answer(MODELS + "?dataset=DEMO");

        assertMembers(page, schemas, "ModelPage");
        assertThat(page.path("dataset").asString()).isEqualTo("DEMO");
        assertThat(page.path("period")).isEqualTo(JSON.readTree("{\"from\": \"2087-03-03\", \"to\": \"2090-02-26\"}"));
        assertThat(page.path("page").asInt()).isZero();
        assertThat(page.path("size").asInt()).isEqualTo(20);
        assertThat(page.path("totalItems").asLong()).isEqualTo(2);
        assertThat(page.path("totalPages").asInt()).isEqualTo(1);
        assertThat(page.path("items")).hasSize(2);
        JsonNode rejected = page.path("items").get(0);
        JsonNode current = page.path("items").get(1);
        assertMembers(current, schemas, "ModelVersion");
        assertThat(rejected.path("version").asInt()).isEqualTo(2);
        assertThat(rejected.path("status").asString()).as("the same weeks again: it is not better").isEqualTo("REJECTED");
        assertThat(rejected.path("runId").asString()).isEqualTo(second.toString());
        assertThat(rejected.path("trainedAt").asString()).isEqualTo("2090-03-04T15:01:00Z");
        assertThat(current.path("version").asInt()).isEqualTo(1);
        assertThat(current.path("status").asString()).isEqualTo("CURRENT");
        assertThat(current.path("runId").asString()).isEqualTo(first.toString());
        assertThat(current.path("trainedAt").asString()).isEqualTo("2090-03-04T15:00:00Z");
        assertThat(current.path("weeksUsed").asInt()).isEqualTo(156);
        assertThat(current.path("backtestWeeks").asInt()).isEqualTo(8);
        assertThat(current.path("wape").asDouble()).as("the error of the fictitious data").isCloseTo(0.1595, within(0.0001));
        assertThat(current.path("mape").asDouble()).isCloseTo(0.4041, within(0.0001));
        assertThat(current.path("mapeSkippedWeeks").asInt()).isEqualTo(74);
        assertThat(current.path("intervalCoverage").asDouble()).isCloseTo(0.7813, within(0.0001));
        assertThat(current.path("series")).hasSize(32);
        assertMembers(current.path("series").get(0), schemas, "ModelSeries");
        assertThat(current.path("series").get(0).path("bloodType").asString()).isEqualTo("O_NEG");
        assertThat(current.path("series").get(0).path("component").asString()).isEqualTo("WHOLE_BLOOD");
        assertThat(current.path("series")).allSatisfy(series -> {
            switch (series.path("method").asString()) {
                case "MOVING_AVERAGE" -> assertThat(new TreeSet<>(series.path("parameters").propertyNames()))
                        .containsExactly("window");
                case "HOLT" -> assertThat(new TreeSet<>(series.path("parameters").propertyNames()))
                        .containsExactly("alpha", "beta");
                default -> assertThat(new TreeSet<>(series.path("parameters").propertyNames()))
                        .containsExactly("alpha", "beta", "gamma", "seasonLength");
            }
        });

        JsonNode lastPage = answer(MODELS + "?dataset=DEMO&page=1&size=1");
        assertThat(lastPage.path("items")).extracting(item -> item.path("version").asInt()).containsExactly(1);
        assertThat(lastPage.path("page").asInt()).isEqualTo(1);
        assertThat(lastPage.path("size").asInt()).isEqualTo(1);
        assertThat(lastPage.path("totalPages").asInt()).isEqualTo(2);
        assertThat(answer(FORECASTS + "?dataset=DEMO").path("modelVersion").asInt())
                .as("the rejected version changes no forecast").isEqualTo(1);
    }

    @Test
    void beforeTheFirstTrainingThereAreNoVersions() throws Exception {
        JsonNode page = answer(MODELS);

        assertThat(page).isEqualTo(JSON.readTree("""
                {"dataset": "REAL", "period": null, "updatedAt": null, "dataSince": null, "items": [], "page": 0,
                 "size": 20, "totalItems": 0, "totalPages": 0}
                """));
    }

    @Test
    void aParameterThatCannotBeReadIsNamedAndNothingElseIsSaid() throws Exception {
        assertInvalid(FORECASTS + "?bloodType=O&component=BLOOD&dataset=TEST", "bloodType", "component", "dataset");
        assertInvalid(FORECASTS + "?bloodType=o_pos", "bloodType");
        assertInvalid(MODELS + "?page=-1", "page");
        assertInvalid(MODELS + "?page=10001", "page");
        assertInvalid(MODELS + "?size=0", "size");
        assertInvalid(MODELS + "?size=51", "size");
        assertInvalid(MODELS + "?page=one&size=1.5&dataset=x", "dataset", "page", "size");
        assertInvalid(MODELS + "?size=99999999999", "size");
        assertThat(answer(MODELS + "?page=10000&size=50").path("size").asInt()).isEqualTo(50);
        assertThat(answer(MODELS + "?page=0&size=1").path("size").asInt()).isEqualTo(1);
    }

    @Test
    void onlyTheRolesOfTheContractReadThem() throws Exception {
        for (String role : List.of("recruitment", "logistics", "administrator", "auditor", "agent")) {
            assertThat(ask(get(FORECASTS), role).getStatus()).as(role + " forecasts").isEqualTo(200);
        }
        for (String role : List.of("recruitment", "logistics", "administrator", "auditor")) {
            assertThat(ask(get(MODELS), role).getStatus()).as(role + " models").isEqualTo(200);
        }
        for (String role : List.of("donor", "hospital")) {
            MockHttpServletResponse refused = ask(get(FORECASTS), role);
            assertThat(refused.getStatus()).as(role + " forecasts").isEqualTo(403);
            assertThat(refused.getContentAsString()).as(role).isEmpty();
        }
        for (String role : List.of("donor", "hospital", "agent")) {
            assertThat(ask(get(MODELS), role).getStatus()).as(role + " models").isEqualTo(403);
        }
        assertThat(mvc.perform(get(FORECASTS)).andReturn().getResponse().getStatus()).as("no token").isEqualTo(401);
        assertThat(mvc.perform(get(MODELS)).andReturn().getResponse().getStatus()).as("no token").isEqualTo(401);
    }

    @Test
    void withoutClickHouseTheyAnswer503AndNeverAnEmptyForecast() throws Exception {
        assertThat(ask(get(FORECASTS), "logistics").getStatus()).isEqualTo(200);
        LINE.cut();
        try {
            for (String path : List.of(FORECASTS, MODELS)) {
                MockHttpServletResponse response = ask(get(path), "logistics");
                assertThat(response.getStatus()).as(path).isEqualTo(503);
                assertThat(response.getHeader("Retry-After")).isEqualTo("5");
                assertThat(JSON.readTree(response.getContentAsString()).path("type").asString())
                        .isEqualTo("https://yawar.ec/problems/analytics-unavailable");
            }
        } finally {
            LINE.restore();
        }
    }

    @Test
    void theExpiryRiskUsesTheWeeklyDemandOfTheCurrentModel() throws Exception {
        assertThat(demandForecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).as("before any model").isEmpty();
        demoData.generate();
        trainTheDemoModel();

        JsonNode weeks = answer(FORECASTS + "?dataset=DEMO&bloodType=O_POS&component=RBC").path("items").path(0)
                .path("weeks");
        assertThat(weeks).hasSize(4);
        double mean = 0;
        for (JsonNode week : weeks) {
            mean += week.path("demand").asDouble() / 4;
        }

        assertThat(demandForecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).isPresent();
        assertThat(demandForecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC").getAsDouble())
                .isCloseTo(mean, within(0.01));
        assertThat(demandForecast.weeklyDemand(Dataset.REAL, "O_POS", "RBC")).as("the other dataset").isEmpty();
    }
}
