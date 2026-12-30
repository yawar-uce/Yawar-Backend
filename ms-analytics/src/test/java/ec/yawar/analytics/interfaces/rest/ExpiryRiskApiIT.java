package ec.yawar.analytics.interfaces.rest;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.blocked;
import static ec.yawar.analytics.History.released;
import static ec.yawar.analytics.History.reserved;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import java.io.Reader;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.yaml.snakeyaml.Yaml;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/v1/analytics/expiry-risk} as docs/openapi/ms-analytics.yaml describes it, on real ClickHouse. There
 * is no forecast yet, so every unit that expires within seven days is at risk. Now is 4 March 2090, 10:00 in
 * Guayaquil.
 */
class ExpiryRiskApiIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String EXPIRY_RISK = "/api/v1/analytics/expiry-risk";
    private static final String BANK = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final Instant BEFORE = Instant.parse("2090-03-01T12:00:00Z");

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    private static Instant inDays(int days) {
        return NOW.plus(Duration.ofDays(days));
    }

    private void aStockThatExpiresSoon() {
        History.write(clickHouse, NOW,
                // Platelets: three expire this week, one later.
                available("p1", 2, BEFORE, BANK, "AB_POS", "PLATELETS", inDays(1)),
                available("p2", 2, BEFORE, BANK, "AB_POS", "PLATELETS", inDays(2)),
                available("p3", 2, BEFORE, BANK, "AB_POS", "PLATELETS", inDays(7)),
                available("p4", 2, BEFORE, BANK, "AB_POS", "PLATELETS", inDays(8)),
                // Red cells: one expires in five days; the others are not available or have already expired.
                available("r1", 2, BEFORE, BANK, "O_NEG", "RBC", inDays(5)),
                available("r2", 2, BEFORE, BANK, "O_NEG", "RBC", inDays(40)),
                available("r-held", 2, BEFORE, BANK, "O_NEG", "RBC", inDays(1)),
                reserved("res", 1, BEFORE.plusSeconds(60), "O_NEG", "RBC", BANK, inDays(1), "r-held"),
                available("r-blocked", 2, BEFORE, BANK, "O_NEG", "RBC", inDays(1)),
                blocked("r-blocked", 3, BEFORE.plusSeconds(60), BANK, "O_NEG", "RBC", null),
                available("r-stale", 2, BEFORE, BANK, "O_NEG", "RBC", NOW.minusSeconds(1)),
                // Plasma: nothing expires soon.
                available("f1", 2, BEFORE, BANK, "A_POS", "PLASMA", inDays(300)),
                // Heard of only in part: its blood type is not known.
                released("r-old", 2, BEFORE, "unknown-1"));
    }

    @Test
    void withoutAForecastItAnswersTheUnitsThatExpireWithinSevenDays() throws Exception {
        aStockThatExpiresSoon();

        MockHttpServletResponse response = ask(get(EXPIRY_RISK), "logistics");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {
                  "dataset": "REAL",
                  "period": {"from": "2090-03-04", "to": "2090-12-29"},
                  "updatedAt": "2090-03-04T15:00:00.012Z",
                  "dataSince": "2090-03-01T12:00:00Z",
                  "totalAtRisk": 4,
                  "items": [
                    {"bloodType": "AB_POS", "component": "PLATELETS", "available": 4, "unitsAtRisk": 3,
                     "firstExpiry": "2090-03-05", "weeklyDemand": null, "forecastStatus": "INSUFFICIENT_DATA"},
                    {"bloodType": "O_NEG", "component": "RBC", "available": 2, "unitsAtRisk": 1,
                     "firstExpiry": "2090-03-09", "weeklyDemand": null, "forecastStatus": "INSUFFICIENT_DATA"},
                    {"bloodType": "A_POS", "component": "PLASMA", "available": 1, "unitsAtRisk": 0,
                     "firstExpiry": "2090-12-29", "weeklyDemand": null, "forecastStatus": "INSUFFICIENT_DATA"}
                  ]
                }
                """));
    }

    @Test
    @SuppressWarnings("unchecked")
    void itsMembersAreExactlyThoseOfTheContract() throws Exception {
        aStockThatExpiresSoon();
        Map<String, Object> schemas;
        try (Reader reader = Files.newBufferedReader(Path.of("..", "docs", "openapi", "ms-analytics.yaml"))) {
            Map<String, Object> document = new Yaml().load(reader);
            schemas = (Map<String, Object>) ((Map<String, Object>) document.get("components")).get("schemas");
        }

        JsonNode risk = JSON.readTree(ask(get(EXPIRY_RISK), "auditor").getContentAsString());

        assertThat(new TreeSet<>(risk.propertyNames())).isNotEmpty().isEqualTo(new TreeSet<>(
                ((Map<String, Object>) ((Map<String, Object>) schemas.get("ExpiryRisk")).get("properties")).keySet()));
        assertThat(new TreeSet<>(risk.path("items").path(0).propertyNames())).isNotEmpty().isEqualTo(new TreeSet<>(
                ((Map<String, Object>) ((Map<String, Object>) schemas.get("ExpiryRiskItem")).get("properties")).keySet()));
    }

    @Test
    void withoutUnitsNothingIsAtRisk() throws Exception {
        assertThat(JSON.readTree(ask(get(EXPIRY_RISK), "administrator").getContentAsString())).isEqualTo(JSON.readTree("""
                {"dataset": "REAL", "period": {"from": "2090-03-04", "to": "2090-03-04"}, "updatedAt": null,
                 "dataSince": null, "totalAtRisk": 0, "items": []}
                """));
    }

    @Test
    void theDemoDatasetHasNoUnitsAtRisk() throws Exception {
        aStockThatExpiresSoon();

        JsonNode demo = JSON.readTree(ask(get(EXPIRY_RISK).param("dataset", "DEMO"), "logistics").getContentAsString());

        assertThat(demo.path("dataset").asString()).isEqualTo("DEMO");
        assertThat(demo.path("items")).isEmpty();
        assertThat(demo.path("totalAtRisk").asLong()).isZero();
        assertThat(demo.path("dataSince").isNull()).isTrue();
    }

    @Test
    void aDatasetThatDoesNotExistIsRefused() throws Exception {
        MockHttpServletResponse response = ask(get(EXPIRY_RISK).param("dataset", "TEST"), "logistics");

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/invalid-request", "title": "Datos no válidos", "status": 400,
                 "detail": "Revisa los datos enviados.", "instance": "/api/v1/analytics/expiry-risk",
                 "fields": ["dataset"]}
                """));
    }

    @Test
    void onlyTheRolesOfTheContractReadIt() throws Exception {
        for (String role : List.of("logistics", "administrator", "auditor")) {
            assertThat(ask(get(EXPIRY_RISK), role).getStatus()).as(role).isEqualTo(200);
        }
        for (String role : List.of("recruitment", "donor", "hospital", "agent")) {
            assertThat(ask(get(EXPIRY_RISK), role).getStatus()).as(role).isEqualTo(403);
        }
        assertThat(mvc.perform(get(EXPIRY_RISK)).andReturn().getResponse().getStatus()).as("no token").isEqualTo(401);
    }

    @Test
    void withoutClickHouseItAnswers503AndNeverAnEmptyList() throws Exception {
        aStockThatExpiresSoon();
        LINE.cut();

        MockHttpServletResponse response = ask(get(EXPIRY_RISK), "logistics");

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("5");
        assertThat(JSON.readTree(response.getContentAsString()).path("type").asString())
                .isEqualTo("https://yawar.ec/problems/analytics-unavailable");

        LINE.restore();
        eventually(Duration.ofSeconds(20), () -> {
            try {
                assertThat(ask(get(EXPIRY_RISK), "logistics").getStatus()).isEqualTo(200);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
    }

    private MockHttpServletResponse ask(MockHttpServletRequestBuilder request, String role) throws Exception {
        return mvc.perform(request.with(role(role))).andReturn().getResponse();
    }
}
