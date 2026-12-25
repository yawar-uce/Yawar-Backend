package ec.yawar.analytics.interfaces.rest;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.campaignClosed;
import static ec.yawar.analytics.History.campaignLaunched;
import static ec.yawar.analytics.History.delivered;
import static ec.yawar.analytics.History.donation;
import static ec.yawar.analytics.History.excursion;
import static ec.yawar.analytics.History.expired;
import static ec.yawar.analytics.History.released;
import static ec.yawar.analytics.History.requestCreated;
import static ec.yawar.analytics.History.requestDelivered;
import static ec.yawar.analytics.History.reserved;
import static ec.yawar.analytics.History.stockCritical;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import java.io.IOException;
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
 * {@code GET /api/v1/analytics/dashboard} as docs/openapi/ms-analytics.yaml describes it, on real ClickHouse. Now is
 * Saturday 4 March 2090, 10:00 in Guayaquil: without dates the period goes from 3 February to 4 March.
 */
class DashboardApiIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String DASHBOARD = "/api/v1/analytics/dashboard";
    private static final String POINT = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final String OTHER_POINT = "0e3f1d5c-0000-4000-8000-000000000002";
    private static final Instant INSIDE = Instant.parse("2090-03-02T12:00:00Z");
    private static final Instant LONG_AGO = Instant.parse("2090-01-10T12:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2090-06-01T00:00:00Z");

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    /** A small network: 20 events; the last real one is stored 18 ms after {@link #NOW}. */
    private void aNetworkWithHistory() {
        History.write(clickHouse, NOW,
                donation("old", LONG_AGO, POINT),
                available("u1", 2, INSIDE, POINT, "O_NEG", "RBC", EXPIRES),
                available("u2", 2, INSIDE, POINT, "O_NEG", "RBC", EXPIRES),
                reserved("r1", 1, INSIDE.plusSeconds(60), "O_NEG", "RBC", POINT, EXPIRES, "u2"),
                available("u3", 2, INSIDE, OTHER_POINT, "A_POS", "PLASMA", EXPIRES),
                released("r-old", 2, INSIDE, "heard-of-only-in-part"),
                donation("d1", INSIDE, POINT),
                donation("d2", INSIDE.plusSeconds(60), OTHER_POINT),
                available("e1", 2, INSIDE, POINT, "O_POS", "PLATELETS", INSIDE.plusSeconds(60)),
                expired("e1", 3, INSIDE.plusSeconds(120), POINT, "O_POS", "PLATELETS", INSIDE.plusSeconds(60)),
                available("g1", 2, INSIDE, OTHER_POINT, "A_POS", "RBC", EXPIRES),
                reserved("r2", 1, INSIDE.plusSeconds(60), "A_POS", "RBC", OTHER_POINT, EXPIRES, "g1"),
                delivered("r2", 3, INSIDE.plusSeconds(6 * 3600), "g1"),
                requestCreated("q1", INSIDE, "A_POS", "RBC", 3),
                requestDelivered("q1", INSIDE.plusSeconds(6 * 3600), "A_POS", "RBC", 3),
                stockCritical(POINT, INSIDE, "O_NEG", "RBC"),
                excursion("x-demo", INSIDE, true),
                campaignLaunched("c1", INSIDE, false),
                campaignClosed("c1", INSIDE.plusSeconds(3600), false, 100, 12, null),
                excursion("x-real", INSIDE, null));
    }

    @Test
    void itAnswersEveryIndicatorOfTheLastThirtyDays() throws Exception {
        aNetworkWithHistory();

        MockHttpServletResponse response = ask(get(DASHBOARD), "logistics");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).startsWith("application/json");
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {
                  "dataset": "REAL",
                  "period": {"from": "2090-02-03", "to": "2090-03-04"},
                  "updatedAt": "2090-03-04T15:00:00.019Z",
                  "dataSince": "2090-01-10T12:00:00Z",
                  "pointId": null,
                  "stock": {
                    "items": [
                      {"bloodType": "A_POS", "component": "PLASMA", "available": 1, "reserved": 0},
                      {"bloodType": "O_NEG", "component": "RBC", "available": 1, "reserved": 1}
                    ],
                    "unknownUnits": 1
                  },
                  "donations": {
                    "total": 2,
                    "byWeek": [
                      {"weekStart": "2090-01-30", "count": 0},
                      {"weekStart": "2090-02-06", "count": 0},
                      {"weekStart": "2090-02-13", "count": 0},
                      {"weekStart": "2090-02-20", "count": 0},
                      {"weekStart": "2090-02-27", "count": 2}
                    ]
                  },
                  "expiry": {"expired": 1, "ended": 2, "rate": 0.5},
                  "demand": {
                    "requests": 1,
                    "units": 3,
                    "byWeek": [
                      {"weekStart": "2090-01-30", "units": 0},
                      {"weekStart": "2090-02-06", "units": 0},
                      {"weekStart": "2090-02-13", "units": 0},
                      {"weekStart": "2090-02-20", "units": 0},
                      {"weekStart": "2090-02-27", "units": 3}
                    ],
                    "delivered": 1,
                    "medianHoursToDelivery": 6.0,
                    "p90HoursToDelivery": 6.0
                  },
                  "alerts": {"stockCritical": 1, "excursions": 1},
                  "campaigns": {"launched": 1, "closed": 1, "invited": 100, "appointments": 12, "donations": 0,
                                "masked": true}
                }
                """));
    }

    @Test
    void itsMembersAreExactlyThoseOfTheContract() throws Exception {
        aNetworkWithHistory();
        Map<String, Object> schemas = schemas();

        JsonNode dashboard = JSON.readTree(ask(get(DASHBOARD), "auditor").getContentAsString());

        assertMembers(dashboard, schemas, "Dashboard");
        assertMembers(dashboard.path("period"), schemas, "Period");
        assertMembers(dashboard.path("stock"), schemas, "StockIndicator");
        assertMembers(dashboard.path("stock").path("items").path(0), schemas, "StockLevel");
        assertMembers(dashboard.path("donations"), schemas, "DonationsIndicator");
        assertMembers(dashboard.path("donations").path("byWeek").path(0), schemas, "WeekCount");
        assertMembers(dashboard.path("expiry"), schemas, "ExpiryIndicator");
        assertMembers(dashboard.path("demand"), schemas, "DemandIndicator");
        assertMembers(dashboard.path("demand").path("byWeek").path(0), schemas, "WeekUnits");
        assertMembers(dashboard.path("alerts"), schemas, "AlertsIndicator");
        assertMembers(dashboard.path("campaigns"), schemas, "CampaignsIndicator");
    }

    @Test
    void withDatesItAnswersThatPeriod() throws Exception {
        aNetworkWithHistory();

        JsonNode january = JSON.readTree(ask(get(DASHBOARD).param("from", "2090-01-09").param("to", "2090-01-15"),
                "recruitment").getContentAsString());

        assertThat(january.path("period")).isEqualTo(JSON.readTree("{\"from\": \"2090-01-09\", \"to\": \"2090-01-15\"}"));
        assertThat(january.path("donations")).isEqualTo(JSON.readTree("""
                {"total": 1, "byWeek": [{"weekStart": "2090-01-09", "count": 1}]}
                """));
        assertThat(january.path("demand").path("requests").asLong()).isZero();
        assertThat(january.path("expiry")).isEqualTo(JSON.readTree("{\"expired\": 0, \"ended\": 0, \"rate\": null}"));
        assertThat(january.path("stock").path("items")).as("the stock is the one of now, not of the period").hasSize(2);
    }

    @Test
    void withAPointTheStockTheDonationsTheExpiryAndTheStockAlertsAreItsOwn() throws Exception {
        aNetworkWithHistory();

        JsonNode point = JSON.readTree(ask(get(DASHBOARD).param("pointId", OTHER_POINT), "administrator")
                .getContentAsString());

        assertThat(point.path("pointId").asString()).isEqualTo(OTHER_POINT);
        assertThat(point.path("stock")).isEqualTo(JSON.readTree("""
                {"items": [{"bloodType": "A_POS", "component": "PLASMA", "available": 1, "reserved": 0}],
                 "unknownUnits": 0}
                """));
        assertThat(point.path("donations").path("total").asLong()).isEqualTo(1);
        assertThat(point.path("expiry")).isEqualTo(JSON.readTree("{\"expired\": 0, \"ended\": 1, \"rate\": 0.0}"));
        assertThat(point.path("alerts")).isEqualTo(JSON.readTree("{\"stockCritical\": 0, \"excursions\": 1}"));
        // Always those of the network.
        assertThat(point.path("demand").path("units").asLong()).isEqualTo(3);
        assertThat(point.path("campaigns").path("launched").asLong()).isEqualTo(1);
    }

    @Test
    void theDemoDatasetNeverShowsRealFigures() throws Exception {
        aNetworkWithHistory();

        JsonNode demo = JSON.readTree(ask(get(DASHBOARD).param("dataset", "DEMO"), "logistics").getContentAsString());

        assertThat(demo.path("dataset").asString()).isEqualTo("DEMO");
        assertThat(demo.path("dataSince").asString()).isEqualTo("2090-03-02T12:00:00Z");
        assertThat(demo.path("updatedAt").asString()).isEqualTo("2090-03-04T15:00:00.016Z");
        assertThat(demo.path("stock")).isEqualTo(JSON.readTree("{\"items\": [], \"unknownUnits\": 0}"));
        assertThat(demo.path("donations").path("total").asLong()).isZero();
        assertThat(demo.path("donations").path("byWeek")).hasSize(5);
        assertThat(demo.path("demand").path("units").asLong()).isZero();
        assertThat(demo.path("alerts")).isEqualTo(JSON.readTree("{\"stockCritical\": 0, \"excursions\": 1}"));
        assertThat(demo.path("campaigns").path("launched").asLong()).isZero();
    }

    @Test
    void withoutDataTheDatesOfTheDataAreNullAndEveryIndicatorIsStillThere() throws Exception {
        MockHttpServletResponse response = ask(get(DASHBOARD).param("from", "2090-03-01").param("to", "2090-03-04"),
                "auditor");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {
                  "dataset": "REAL",
                  "period": {"from": "2090-03-01", "to": "2090-03-04"},
                  "updatedAt": null,
                  "dataSince": null,
                  "pointId": null,
                  "stock": {"items": [], "unknownUnits": 0},
                  "donations": {"total": 0, "byWeek": [{"weekStart": "2090-02-27", "count": 0}]},
                  "expiry": {"expired": 0, "ended": 0, "rate": null},
                  "demand": {"requests": 0, "units": 0, "byWeek": [{"weekStart": "2090-02-27", "units": 0}],
                             "delivered": 0, "medianHoursToDelivery": null, "p90HoursToDelivery": null},
                  "alerts": {"stockCritical": 0, "excursions": 0},
                  "campaigns": {"launched": 0, "closed": 0, "invited": 0, "appointments": 0, "donations": 0,
                                "masked": false}
                }
                """));
    }

    @Test
    void aParameterThatCannotBeReadIsNamedAndNothingElseIsSaid() throws Exception {
        assertInvalid(get(DASHBOARD).param("from", "2090-02-30"), "from");
        assertInvalid(get(DASHBOARD).param("from", "02/03/2090"), "from");
        assertInvalid(get(DASHBOARD).param("to", ""), "to");
        assertInvalid(get(DASHBOARD).param("to", "2090-03-04T10:00:00Z"), "to");
        assertInvalid(get(DASHBOARD).param("pointId", "the-main-bank"), "pointId");
        assertInvalid(get(DASHBOARD).param("dataset", "real"), "dataset");
        assertInvalid(get(DASHBOARD).param("dataset", "ALL").param("pointId", "1").param("to", "x").param("from", "y"),
                "dataset", "from", "pointId", "to");
    }

    @Test
    void theLastDateCannotBeBeforeTheFirst() throws Exception {
        MockHttpServletResponse response = ask(get(DASHBOARD).param("from", "2090-03-02").param("to", "2090-03-01"),
                "logistics");

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/invalid-request", "title": "Datos no válidos", "status": 400,
                 "detail": "La fecha final no puede ser anterior a la inicial.",
                 "instance": "/api/v1/analytics/dashboard", "fields": ["from", "to"], "code": "date-range-inverted"}
                """));
        // Only a first date after today: the period would end today, before it starts.
        assertThat(ask(get(DASHBOARD).param("from", "2090-03-05"), "logistics").getStatus()).isEqualTo(400);
    }

    @Test
    void aPeriodHasAtMost366Days() throws Exception {
        assertThat(ask(get(DASHBOARD).param("from", "2089-03-04").param("to", "2090-03-04"), "logistics").getStatus())
                .as("366 days").isEqualTo(200);

        MockHttpServletResponse response = ask(get(DASHBOARD).param("from", "2089-03-03").param("to", "2090-03-04"),
                "logistics");

        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/invalid-request", "title": "Datos no válidos", "status": 400,
                 "detail": "El período no puede pasar de 366 días.",
                 "instance": "/api/v1/analytics/dashboard", "fields": ["from", "to"], "code": "date-range-too-long"}
                """));
    }

    @Test
    void aDateAfterTodayIsAcceptedAndThoseDaysHaveNoData() throws Exception {
        aNetworkWithHistory();

        MockHttpServletResponse response = ask(get(DASHBOARD).param("from", "2090-03-06").param("to", "2090-03-19"),
                "logistics");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(JSON.readTree(response.getContentAsString()).path("donations")).isEqualTo(JSON.readTree("""
                {"total": 0, "byWeek": [{"weekStart": "2090-03-06", "count": 0}, {"weekStart": "2090-03-13", "count": 0}]}
                """));
    }

    @Test
    void onlyTheRolesOfTheContractReadIt() throws Exception {
        for (String role : List.of("recruitment", "logistics", "administrator", "auditor")) {
            assertThat(ask(get(DASHBOARD), role).getStatus()).as(role).isEqualTo(200);
        }
        for (String role : List.of("donor", "hospital", "agent")) {
            MockHttpServletResponse refused = ask(get(DASHBOARD), role);
            assertThat(refused.getStatus()).as(role).isEqualTo(403);
            assertThat(refused.getContentAsString()).as(role).isEmpty();
        }
        assertThat(mvc.perform(get(DASHBOARD)).andReturn().getResponse().getStatus()).as("no token").isEqualTo(401);
    }

    @Test
    void withoutClickHouseItAnswers503AndRecoversByItself() throws Exception {
        aNetworkWithHistory();
        LINE.cut();

        MockHttpServletResponse response = ask(get(DASHBOARD), "logistics");

        assertThat(response.getStatus()).isEqualTo(503);
        assertThat(response.getHeader("Retry-After")).isEqualTo("5");
        assertThat(response.getContentType()).startsWith("application/problem+json");
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/analytics-unavailable", "title": "Indicadores no disponibles",
                 "status": 503, "detail": "No pudimos consultar los indicadores. Intenta de nuevo en unos segundos.",
                 "instance": "/api/v1/analytics/dashboard"}
                """));
        assertThat(mvc.perform(get("/health/ready")).andReturn().getResponse().getStatus()).isEqualTo(503);
        assertThat(mvc.perform(get("/health/live")).andReturn().getResponse().getStatus())
                .as("the service itself is alive: it must not be restarted").isEqualTo(200);

        LINE.restore();

        eventually(Duration.ofSeconds(20), () -> {
            try {
                assertThat(ask(get(DASHBOARD), "logistics").getStatus()).isEqualTo(200);
                assertThat(mvc.perform(get("/health/ready")).andReturn().getResponse().getStatus()).isEqualTo(200);
            } catch (Exception e) {
                throw new AssertionError(e);
            }
        });
        assertThat(JSON.readTree(ask(get(DASHBOARD), "logistics").getContentAsString()).path("donations")
                .path("total").asLong()).isEqualTo(2);
    }

    private MockHttpServletResponse ask(MockHttpServletRequestBuilder request, String role) throws Exception {
        return mvc.perform(request.with(role(role))).andReturn().getResponse();
    }

    private void assertInvalid(MockHttpServletRequestBuilder request, String... fields) throws Exception {
        MockHttpServletResponse response = ask(request, "logistics");
        assertThat(response.getStatus()).isEqualTo(400);
        assertThat(response.getContentType()).startsWith("application/problem+json");
        StringBuilder names = new StringBuilder();
        for (String field : fields) {
            names.append(names.isEmpty() ? "" : ", ").append('"').append(field).append('"');
        }
        assertThat(JSON.readTree(response.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/invalid-request", "title": "Datos no válidos", "status": 400,
                 "detail": "Revisa los datos enviados.", "instance": "/api/v1/analytics/dashboard",
                 "fields": [%s]}
                """.formatted(names)));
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
}
