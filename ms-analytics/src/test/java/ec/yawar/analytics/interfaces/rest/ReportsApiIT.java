package ec.yawar.analytics.interfaces.rest;

import static ec.yawar.analytics.History.available;
import static ec.yawar.analytics.History.campaignClosed;
import static ec.yawar.analytics.History.campaignLaunched;
import static ec.yawar.analytics.History.donation;
import static ec.yawar.analytics.History.excursion;
import static ec.yawar.analytics.History.expired;
import static ec.yawar.analytics.History.requestCreated;
import static ec.yawar.analytics.History.requestDelivered;
import static ec.yawar.analytics.History.reserved;
import static ec.yawar.analytics.History.stockCritical;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.History;
import ec.yawar.analytics.infrastructure.report.PdfText;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockHttpServletResponse;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * {@code GET /api/v1/analytics/reports} as docs/openapi/ms-analytics.yaml describes it, on real ClickHouse. Now is
 * Saturday 4 March 2090, 10:00 in Guayaquil.
 */
class ReportsApiIT extends AbstractAnalyticsIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String REPORTS = "/api/v1/analytics/reports";
    private static final String DASHBOARD = "/api/v1/analytics/dashboard";
    private static final String POINT = "0e3f1d5c-0000-4000-8000-000000000001";
    private static final Instant INSIDE = Instant.parse("2090-03-02T12:00:00Z");
    private static final Instant EXPIRES = Instant.parse("2090-06-01T00:00:00Z");
    private static final List<String> SECTIONS_IN_SPANISH =
            List.of("Existencias", "Donaciones", "Caducidad", "Demanda", "Alertas", "Campañas");

    @BeforeEach
    void emptyHistory() {
        History.clear(clickHouse);
    }

    private void aNetworkWithHistory() {
        History.write(clickHouse, NOW,
                available("u1", 2, INSIDE, POINT, "O_NEG", "RBC", EXPIRES),
                available("u2", 2, INSIDE, POINT, "O_NEG", "RBC", EXPIRES),
                reserved("r1", 1, INSIDE.plusSeconds(60), "O_NEG", "RBC", POINT, EXPIRES, "u2"),
                available("u3", 2, INSIDE, POINT, "A_POS", "PLASMA", EXPIRES),
                donation("d1", INSIDE, POINT),
                donation("d2", INSIDE.minusSeconds(8 * 86400), POINT),
                donation("d3", INSIDE.plusSeconds(60), POINT),
                available("e1", 2, INSIDE, POINT, "O_POS", "PLATELETS", INSIDE.plusSeconds(60)),
                expired("e1", 3, INSIDE.plusSeconds(120), POINT, "O_POS", "PLATELETS", INSIDE.plusSeconds(60)),
                requestCreated("q1", INSIDE, "A_POS", "RBC", 3),
                requestDelivered("q1", INSIDE.plusSeconds(9 * 3600), "A_POS", "RBC", 3),
                requestCreated("q2", INSIDE.minusSeconds(8 * 86400), "O_NEG", "RBC", 4),
                stockCritical(POINT, INSIDE, "O_NEG", "RBC"),
                excursion("x-real", INSIDE, null),
                campaignLaunched("c1", INSIDE, false),
                campaignClosed("c1", INSIDE.plusSeconds(3600), false, 100, 12, null));
    }

    private static MockHttpServletRequestBuilder report(String format, String from, String to) {
        return get(REPORTS).param("format", format).param("from", from).param("to", to);
    }

    @Test
    void theCsvAndThePdfSayTheSameFiguresAsTheDashboard() throws Exception {
        aNetworkWithHistory();

        JsonNode dashboard = JSON.readTree(ask(get(DASHBOARD).param("from", "2090-02-13").param("to", "2090-03-04"),
                "logistics").getContentAsString());
        MockHttpServletResponse csv = ask(report("csv", "2090-02-13", "2090-03-04"), "logistics");
        MockHttpServletResponse pdf = ask(report("pdf", "2090-02-13", "2090-03-04"), "logistics");

        assertThat(csv.getStatus()).isEqualTo(200);
        assertThat(pdf.getStatus()).isEqualTo(200);
        Map<String, String> onTheDashboard = figures(dashboard);
        assertThat(onTheDashboard).hasSize(28)
                .containsEntry("stock,available,O_NEG,RBC,", "1").containsEntry("stock,reserved,O_NEG,RBC,", "1")
                .containsEntry("donations,total,,,", "3").containsEntry("donations,byWeek,,,2090-02-20", "1")
                .containsEntry("expiry,rate,,,", "1.0").containsEntry("demand,units,,,", "7")
                .containsEntry("demand,medianHoursToDelivery,,,", "9.0").containsEntry("campaigns,masked,,,", "true");

        String[] lines = new String(csv.getContentAsByteArray(), StandardCharsets.UTF_8).split("\r\n");
        assertThat(lines[0]).isEqualTo("section,indicator,bloodType,component,weekStart,value");
        Map<String, String> inTheCsv = new LinkedHashMap<>();
        for (int i = 1; i < lines.length; i++) {
            int lastComma = lines[i].lastIndexOf(',');
            inTheCsv.put(lines[i].substring(0, lastComma + 1), lines[i].substring(lastComma + 1));
        }
        assertThat(inTheCsv).as("the CSV and the dashboard").isEqualTo(onTheDashboard);
        assertThat(lines).as("no figure twice").hasSize(1 + onTheDashboard.size());

        List<String> inThePdf = new ArrayList<>();
        for (List<String> page : PdfText.pages(pdf.getContentAsByteArray())) {
            page.stream().filter(line -> SECTIONS_IN_SPANISH.stream().anyMatch(section -> line.startsWith(section + " · ")))
                    .forEach(line -> inThePdf.add(line.substring(line.lastIndexOf(": ") + 2)));
        }
        assertThat(inThePdf).as("the PDF and the CSV, in the same order")
                .containsExactlyElementsOf(inTheCsv.values().stream().map(ReportsApiIT::asThePdfShowsIt).toList());
    }

    @Test
    void theCsvIsAnAttachmentThatIsNotKept() throws Exception {
        aNetworkWithHistory();

        MockHttpServletResponse response = ask(report("csv", "2090-02-13", "2090-03-04"), "auditor");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("text/csv;charset=UTF-8");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"yawar-indicadores-2090-02-13-2090-03-04.csv\"");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        assertThat(new String(response.getContentAsByteArray(), StandardCharsets.UTF_8))
                .startsWith("section,indicator,bloodType,component,weekStart,value\r\nstock,available,A_POS,PLASMA,,1\r\n")
                .contains("\r\ndonations,total,,,,3\r\n").endsWith("campaigns,masked,,,,true\r\n");
    }

    @Test
    void thePdfSaysThePeriodTheDatasetAndWhenItWasGenerated() throws Exception {
        aNetworkWithHistory();

        MockHttpServletResponse response = ask(report("pdf", "2090-02-13", "2090-03-04"), "recruitment");

        assertThat(response.getStatus()).isEqualTo(200);
        assertThat(response.getContentType()).isEqualTo("application/pdf");
        assertThat(response.getHeader("Content-Disposition"))
                .isEqualTo("attachment; filename=\"yawar-indicadores-2090-02-13-2090-03-04.pdf\"");
        assertThat(response.getHeader("Cache-Control")).isEqualTo("no-store");
        List<List<String>> pages = PdfText.pages(response.getContentAsByteArray());
        assertThat(pages).hasSize(1);
        assertThat(pages.getFirst()).startsWith("Indicadores de la red de donación de sangre Yawar",
                "Período: del 2090-02-13 al 2090-03-04", "Conjunto de datos: reales (REAL)",
                "Generado: 2090-03-04 10:00 (hora de Ecuador continental)")
                .contains("Donaciones · total: 3", "Alertas · stock crítico: 1",
                        "Campañas · algún total oculto por ser menor que 5: sí")
                .doesNotContain("DATOS FICTICIOS");
    }

    @Test
    void everyPageOfAReportOfTheMadeUpDataSaysSo() throws Exception {
        aNetworkWithHistory();

        MockHttpServletResponse response = ask(report("pdf", "2089-03-04", "2090-03-04").param("dataset", "DEMO"),
                "administrator");

        assertThat(response.getStatus()).isEqualTo(200);
        List<List<String>> pages = PdfText.pages(response.getContentAsByteArray());
        assertThat(pages).as("366 days: 53 weeks, twice").hasSizeGreaterThan(2)
                .allSatisfy(page -> assertThat(page).contains("DATOS FICTICIOS", "Conjunto de datos: ficticios (DEMO)",
                        "Período: del 2089-03-04 al 2090-03-04"));
        assertThat(pages.stream().flatMap(List::stream).toList()).as("none of the real figures")
                .contains("Donaciones · total: 0", "Demanda · unidades pedidas: 0");
    }

    @Test
    void theFormatAndTheTwoDatesAreRequired() throws Exception {
        assertInvalid(get(REPORTS), "format", "from", "to");
        assertInvalid(get(REPORTS).param("format", "csv").param("to", "2090-03-04"), "from");
        assertInvalid(get(REPORTS).param("format", "pdf").param("from", "2090-03-04"), "to");
        assertInvalid(get(REPORTS).param("from", "2090-03-01").param("to", "2090-03-04"), "format");
        assertInvalid(report("xlsx", "2090-03-01", "2090-03-04"), "format");
        assertInvalid(report("CSV", "2090-03-01", "2090-03-04"), "format");
        assertInvalid(report("csv", "01/03/2090", "2090-02-30"), "from", "to");
        assertInvalid(report("csv", "2090-03-01", "2090-03-04").param("dataset", "demo"), "dataset");
    }

    @Test
    void aReportCoversAtMost366DaysWhateverTheFileAskedFor() throws Exception {
        assertThat(ask(report("csv", "2089-03-04", "2090-03-04"), "logistics").getStatus()).as("366 days")
                .isEqualTo(200);

        MockHttpServletResponse tooLong = ask(report("csv", "2089-03-03", "2090-03-04").accept("text/csv"),
                "logistics");
        assertThat(tooLong.getStatus()).isEqualTo(400);
        assertThat(tooLong.getContentType()).startsWith("application/problem+json");
        assertThat(JSON.readTree(tooLong.getContentAsString())).isEqualTo(JSON.readTree("""
                {"type": "https://yawar.ec/problems/invalid-request", "title": "Datos no válidos", "status": 400,
                 "detail": "El período no puede pasar de 366 días.",
                 "instance": "/api/v1/analytics/reports", "fields": ["from", "to"], "code": "date-range-too-long"}
                """));

        MockHttpServletResponse inverted = ask(report("pdf", "2090-03-02", "2090-03-01").accept("application/pdf"),
                "logistics");
        assertThat(inverted.getStatus()).isEqualTo(400);
        assertThat(JSON.readTree(inverted.getContentAsString()).path("code").asString())
                .isEqualTo("date-range-inverted");
    }

    @Test
    void onlyTheRolesOfTheContractDownloadIt() throws Exception {
        for (String role : List.of("recruitment", "logistics", "administrator", "auditor")) {
            assertThat(ask(report("csv", "2090-03-01", "2090-03-04"), role).getStatus()).as(role).isEqualTo(200);
        }
        for (String role : List.of("donor", "hospital", "agent")) {
            MockHttpServletResponse refused = ask(report("csv", "2090-03-01", "2090-03-04"), role);
            assertThat(refused.getStatus()).as(role).isEqualTo(403);
            assertThat(refused.getContentAsString()).as(role).isEmpty();
        }
        assertThat(mvc.perform(report("csv", "2090-03-01", "2090-03-04")).andReturn().getResponse().getStatus())
                .as("no token").isEqualTo(401);
    }

    @Test
    void withoutClickHouseItAnswers503AndNoHalfFile() throws Exception {
        aNetworkWithHistory();
        LINE.cut();
        try {
            MockHttpServletResponse response = ask(report("pdf", "2090-03-01", "2090-03-04"), "logistics");

            assertThat(response.getStatus()).isEqualTo(503);
            assertThat(response.getHeader("Retry-After")).isEqualTo("5");
            assertThat(response.getContentType()).startsWith("application/problem+json");
            assertThat(response.getHeader("Content-Disposition")).isNull();
            assertThat(JSON.readTree(response.getContentAsString()).path("type").asString())
                    .isEqualTo("https://yawar.ec/problems/analytics-unavailable");
        } finally {
            LINE.restore();
        }
    }

    /** Every figure of the dashboard, read from its JSON without the code of the reports: key → value as text. */
    private static Map<String, String> figures(JsonNode dashboard) {
        Map<String, String> figures = new LinkedHashMap<>();
        for (String section : List.of("stock", "donations", "expiry", "demand", "alerts", "campaigns")) {
            for (Map.Entry<String, JsonNode> member : dashboard.path(section).properties()) {
                if (!member.getValue().isArray()) {
                    figures.put(section + "," + member.getKey() + ",,,", text(member.getValue()));
                    continue;
                }
                for (JsonNode item : member.getValue()) {
                    for (Map.Entry<String, JsonNode> figure : item.properties()) {
                        if (item.has("weekStart") && !figure.getKey().equals("weekStart")) {
                            figures.put(section + "," + member.getKey() + ",,," + item.path("weekStart").asString(),
                                    text(figure.getValue()));
                        } else if (item.has("bloodType") && figure.getValue().isNumber()) {
                            figures.put(section + "," + figure.getKey() + "," + item.path("bloodType").asString() + ","
                                    + item.path("component").asString() + ",", text(figure.getValue()));
                        }
                    }
                }
            }
        }
        return figures;
    }

    private static String text(JsonNode value) {
        return value.isNull() ? "" : value.asString();
    }

    private static String asThePdfShowsIt(String value) {
        return switch (value) {
            case "" -> "sin datos";
            case "true" -> "sí";
            case "false" -> "no";
            default -> value;
        };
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
                 "detail": "Revisa los datos enviados.", "instance": "/api/v1/analytics/reports",
                 "fields": [%s]}
                """.formatted(names)));
    }
}
