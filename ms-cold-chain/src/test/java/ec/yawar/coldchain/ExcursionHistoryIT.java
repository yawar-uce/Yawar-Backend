package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.Mockito.doAnswer;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The excursion history of a fridge against the real database (YAW-244): period, status, order and pages. */
class ExcursionHistoryIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private static Instant daysAgo(long days) {
        return Instant.now().minus(days, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
    }

    /** One closed excursion that started at {@code start} and lasted {@code seconds} (out of range, then back). */
    private void closedExcursion(UUID fridge, Instant start, long seconds) {
        report(fridge, start, 9.0);
        if (seconds >= 40) {
            report(fridge, start.plusSeconds(40), 9.5);
        }
        report(fridge, start.plusSeconds(seconds), 4.0);
    }

    /** A fridge with four closed excursions (10, 5, 2 and 1 days ago; the 5-day one exceeded the allowed time) and an open one. */
    private UUID fridgeWithHistory() throws Exception {
        UUID fridge = dashFridge("history");
        closedExcursion(fridge, daysAgo(10), 20);
        closedExcursion(fridge, daysAgo(5), 90);
        closedExcursion(fridge, daysAgo(2), 20);
        closedExcursion(fridge, daysAgo(1), 20);
        report(fridge, Instant.now().minusSeconds(30), 9.0);
        return fridge;
    }

    private JsonNode history(UUID fridge, String query) throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/" + fridge + "/excursions" + query, "logistics")
                .andExpect(status().isOk()).andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andReturn().getResponse().getContentAsString());
    }

    /**
     * A page and its total are read in one snapshot only if the transaction really is REPEATABLE READ where the two
     * statements run (the adapter joins the one that the use case opens). Asked from inside the adapter, as the database
     * sees it.
     */
    @Test
    void theTotalAndThePageOfTheListsAreReadInOneRepeatableReadTransaction() throws Exception {
        UUID fridge = fridgeWithHistory();
        List<String> seen = new CopyOnWriteArrayList<>();
        org.mockito.stubbing.Answer<Object> ask = call -> {
            seen.add(jdbc.sql("SHOW transaction_isolation").query(String.class).single() + (jdbc.sql(
                    "SHOW transaction_read_only").query(String.class).single().equals("on") ? ", read only" : ""));
            return call.callRealMethod();
        };
        doAnswer(ask).when(dashboardPort).list(any(), anyInt(), anyInt(), any());
        doAnswer(ask).when(dashboardPort).excursions(any(), any(), any(), any(), anyInt(), anyInt(), any());

        getAs("/api/v1/fridges?size=1", "logistics").andExpect(status().isOk());
        history(fridge, "?size=1");

        assertThat(seen).containsExactly("repeatable read, read only", "repeatable read, read only");
    }

    @Test
    void theHistoryIsNewestFirstWithTheOpenExcursionOnTop() throws Exception {
        UUID fridge = fridgeWithHistory();

        JsonNode page = history(fridge, "");

        assertThat(page.get("total").asLong()).isEqualTo(5);
        assertThat(page.get("fridgeId").asString()).isEqualTo(fridge.toString());
        JsonNode items = page.get("items");
        assertThat(items).hasSize(5);
        assertThat(items.get(0).get("status").asString()).isEqualTo("OPEN");
        assertThat(items.get(0).get("endedAt").isNull()).isTrue();
        assertThat(items.get(0).get("durationSeconds").asLong()).isBetween(29L, 120L);
        List<Instant> starts = items.valueStream().map(i -> Instant.parse(i.get("startedAt").asString())).toList();
        assertThat(starts).isSortedAccordingTo(java.util.Comparator.reverseOrder());
        // The closed ones: end, duration and whether the allowed time (30 s) was exceeded.
        JsonNode exceeded = items.get(3);
        assertThat(exceeded.get("status").asString()).isEqualTo("CLOSED");
        assertThat(exceeded.get("durationSeconds").asLong()).isEqualTo(90);
        assertThat(exceeded.get("exceededAllowedTime").asBoolean()).isTrue();
        assertThat(Instant.parse(exceeded.get("exceededAt").asString())).isEqualTo(starts.get(3).plusSeconds(40));
        assertThat(Instant.parse(exceeded.get("endedAt").asString())).isEqualTo(starts.get(3).plusSeconds(90));
        JsonNode brief = items.get(2);
        assertThat(brief.get("durationSeconds").asLong()).isEqualTo(20);
        assertThat(brief.get("exceededAllowedTime").asBoolean()).isFalse();
        assertThat(brief.get("exceededAt").isNull()).isTrue();
        // The period defaults to 30 days ending now.
        assertThat(Duration.between(Instant.parse(page.get("from").asString()), Instant.parse(page.get("to").asString())))
                .isEqualTo(Duration.ofDays(30));
    }

    @Test
    void theStatusFiltersAndAnotherFridgeNeverLeaksIn() throws Exception {
        UUID fridge = fridgeWithHistory();
        UUID other = dashFridge("other");
        closedExcursion(other, daysAgo(3), 20);

        assertThat(history(fridge, "?status=CLOSED").get("total").asLong()).isEqualTo(4);
        JsonNode open = history(fridge, "?status=OPEN");
        assertThat(open.get("total").asLong()).isEqualTo(1);
        assertThat(open.get("items").get(0).get("status").asString()).isEqualTo("OPEN");
        assertThat(history(other, "").get("total").asLong()).isEqualTo(1);
    }

    @Test
    void thePeriodIsInclusiveAtTheStartAndExclusiveAtTheEnd() throws Exception {
        UUID fridge = fridgeWithHistory();
        List<String> starts = history(fridge, "").get("items").valueStream().map(i -> i.get("startedAt").asString())
                .toList();   // [open, 1d, 2d, 5d, 10d]
        String oneDay = starts.get(1);
        String twoDays = starts.get(2);
        String fiveDays = starts.get(3);

        // [5d, 2d): the 5-day one (inclusive start), not the 2-day one (exclusive end).
        JsonNode window = history(fridge, "?from=" + fiveDays + "&to=" + twoDays);
        assertThat(window.get("total").asLong()).isEqualTo(1);
        assertThat(window.get("items").get(0).get("startedAt").asString()).isEqualTo(fiveDays);
        // [2d, 1d]: one more instant on the end brings the 1-day one in.
        assertThat(history(fridge, "?from=" + twoDays + "&to=" + Instant.parse(oneDay).plusSeconds(1)).get("total")
                .asLong()).isEqualTo(2);
        // Before everything, and an empty window: nothing, not an error.
        JsonNode none = history(fridge, "?from=2026-01-01T00:00:00Z&to=2026-01-02T00:00:00Z");
        assertThat(none.get("total").asLong()).isZero();
        assertThat(none.get("items")).isEmpty();
    }

    @Test
    void theHistoryIsPaginatedWithoutRepeatsOrGaps() throws Exception {
        UUID fridge = fridgeWithHistory();
        Set<String> seen = new HashSet<>();

        for (int page = 0; page < 3; page++) {
            JsonNode body = history(fridge, "?size=2&page=" + page);
            assertThat(body.get("total").asLong()).isEqualTo(5);
            assertThat(body.get("size").asInt()).isEqualTo(2);
            assertThat(body.get("items")).hasSize(page < 2 ? 2 : 1);
            body.get("items").forEach(i -> assertThat(seen.add(i.get("id").asString())).isTrue());
        }
        assertThat(seen).hasSize(5);
        JsonNode beyond = history(fridge, "?size=2&page=3");
        assertThat(beyond.get("items")).isEmpty();
        assertThat(beyond.get("total").asLong()).isEqualTo(5);
    }

    @Test
    void anUnknownFridgeIs404AndABadQueryIs400WithAProblem() throws Exception {
        UUID fridge = dashFridge("bad");
        String bad = "https://yawar.ec/problems/invalid-request";
        String base = "/api/v1/fridges/" + fridge + "/excursions";

        getAs("/api/v1/fridges/" + UUID.randomUUID() + "/excursions", "logistics").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/fridge-not-found"));
        getAs("/api/v1/fridges/not-a-uuid/excursions", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(bad));
        getAs(base + "?from=2026-12-01T00:00:00Z&to=2026-12-01T00:00:00Z", "logistics").andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value(bad)).andExpect(jsonPath("$.title").value("Datos no válidos"))
                .andExpect(jsonPath("$.fields[0]").value("from"));
        getAs(base + "?from=2026-12-02T00:00:00Z&to=2026-12-01T00:00:00Z", "logistics").andExpect(status().isBadRequest());
        // 366 days is the most; one second more is refused.
        getAs(base + "?from=2025-01-01T00:00:00Z&to=2026-01-02T00:00:01Z", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("to"));
        getAs(base + "?from=2025-01-01T00:00:00Z&to=2026-01-02T00:00:00Z", "logistics").andExpect(status().isOk());
        getAs(base + "?from=1999-12-31T00:00:00Z&to=2000-02-01T00:00:00Z", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?from=%2B999999999-01-01T00:00:00Z", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?from=yesterday", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?status=BROKEN", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("status"));
        getAs(base + "?status=open", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?size=51", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?size=0", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?page=-1", "logistics").andExpect(status().isBadRequest());
    }

    @Test
    void onlyLogisticsReadsTheHistory() throws Exception {
        UUID fridge = dashFridge("roles");
        String uri = "/api/v1/fridges/" + fridge + "/excursions";

        mvc.perform(get(uri)).andExpect(status().isUnauthorized());
        for (String other : List.of("donor", "hospital", "recruitment", "administrator", "auditor")) {
            getAs(uri, other).andExpect(status().isForbidden());
        }
        getAs(uri, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
    }
}
