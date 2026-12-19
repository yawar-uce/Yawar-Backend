package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.FridgeSummary;
import ec.yawar.coldchain.application.FridgeDashboard.Overview;
import ec.yawar.coldchain.domain.FridgeStatus;
import ec.yawar.coldchain.domain.Reading;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The status, the detail and the summary of the dashboard against the real database (YAW-244). */
class DashboardApiIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Duration STALE = Duration.ofSeconds(60);

    private Instant ago(long seconds) {
        return Instant.now().minusSeconds(seconds).truncatedTo(ChronoUnit.MILLIS);
    }

    @Test
    void theStatusIsDerivedFromTheLastReadingAndTheOpenExcursion() throws Exception {
        UUID inRange = dashFridge("in-range");
        UUID hot = dashFridge("hot");
        UUID neverReported = dashFridge("never");
        UUID quiet = dashFridge("quiet");
        UUID silentOpen = dashFridge("silent-open");
        UUID recovered = dashFridge("recovered");
        UUID exceeded = dashFridge("exceeded");
        UUID outOfRangeNoExcursion = dashFridge("no-row");
        report(inRange, ago(5), 4.0);
        report(hot, ago(5), 8.0);
        report(quiet, ago(300), 4.0);
        report(silentOpen, ago(300), 9.0);
        report(recovered, ago(20), 9.0);
        report(recovered, ago(10), 4.0);
        report(exceeded, ago(100), 9.0);
        report(exceeded, ago(40), 9.5);
        // A reading outside the range that never went through the detection: the status still says so.
        readingStore.insertNew(List.of(new Reading(outOfRangeNoExcursion, ago(5), 9.0)));

        fridgeAs(inRange, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_RANGE"))
                .andExpect(jsonPath("$.silent").value(false)).andExpect(jsonPath("$.lastReading.temperature").value(4.0))
                .andExpect(jsonPath("$.openExcursion").value(nullValue()))
                .andExpect(jsonPath("$.tempMin").value(2.0)).andExpect(jsonPath("$.tempMax").value(6.0));
        fridgeAs(hot, "logistics").andExpect(jsonPath("$.status").value("EXCURSION"))
                .andExpect(jsonPath("$.silent").value(false)).andExpect(jsonPath("$.openExcursion.id").isNotEmpty())
                .andExpect(jsonPath("$.openExcursion.exceededAllowedTime").value(false))
                .andExpect(jsonPath("$.openExcursion.exceededAt").value(nullValue()));
        fridgeAs(neverReported, "logistics").andExpect(jsonPath("$.status").value("NO_DATA"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.lastReading").value(nullValue()))
                .andExpect(jsonPath("$.openExcursion").value(nullValue()));
        // Silent: the last reading is still shown, the status says nothing can be said about it.
        fridgeAs(quiet, "logistics").andExpect(jsonPath("$.status").value("NO_DATA"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.lastReading.temperature").value(4.0));
        // An open excursion wins over silence: the sensor stopped while the fridge was out of range.
        fridgeAs(silentOpen, "logistics").andExpect(jsonPath("$.status").value("EXCURSION"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.openExcursion.id").isNotEmpty());
        fridgeAs(recovered, "logistics").andExpect(jsonPath("$.status").value("IN_RANGE"))
                .andExpect(jsonPath("$.openExcursion").value(nullValue()));
        fridgeAs(exceeded, "logistics").andExpect(jsonPath("$.status").value("EXCURSION"))
                .andExpect(jsonPath("$.openExcursion.exceededAllowedTime").value(true))
                .andExpect(jsonPath("$.openExcursion.exceededAt").isNotEmpty())
                .andExpect(jsonPath("$.openExcursion.durationSeconds").value(org.hamcrest.Matchers.greaterThanOrEqualTo(99)));
        fridgeAs(outOfRangeNoExcursion, "logistics").andExpect(jsonPath("$.status").value("EXCURSION"))
                .andExpect(jsonPath("$.openExcursion").value(nullValue()));
    }

    @Test
    void theLimitsOfTheRangeAndOfTheStalenessAreInclusive() throws Exception {
        Instant now = Instant.now().truncatedTo(ChronoUnit.MICROS);
        Freshness freshness = new Freshness(now, STALE);
        record Case(String name, Instant measured, double temperature, FridgeStatus status, boolean silent) {
        }
        List<Case> cases = List.of(
                new Case("lower limit", now.minusSeconds(1), 2.0, FridgeStatus.IN_RANGE, false),
                new Case("upper limit", now.minusSeconds(1), 6.0, FridgeStatus.IN_RANGE, false),
                new Case("just below", now.minusSeconds(1), 1.999, FridgeStatus.EXCURSION, false),
                new Case("just above", now.minusSeconds(1), 6.001, FridgeStatus.EXCURSION, false),
                new Case("exactly the staleness limit", now.minus(STALE), 4.0, FridgeStatus.IN_RANGE, false),
                new Case("one microsecond older", now.minus(STALE).minus(1, ChronoUnit.MICROS), 4.0,
                        FridgeStatus.NO_DATA, true),
                new Case("silent and out of range, no excursion row", now.minus(STALE).minusSeconds(1), 9.0,
                        FridgeStatus.NO_DATA, true));
        for (Case c : cases) {
            UUID fridge = dashFridge("limit");
            readingStore.insertNew(List.of(new Reading(fridge, c.measured(), c.temperature())));
            FridgeSummary summary = dashboardPort.find(fridge, freshness).orElseThrow();
            assertThat(summary.status()).as(c.name()).isEqualTo(c.status());
            assertThat(summary.silent()).as(c.name() + " silent").isEqualTo(c.silent());
        }
    }

    @Test
    void theListFiltersByStatusAndWalksEveryFridgeOnce() throws Exception {
        long noDataBefore = total("?status=NO_DATA");
        long allBefore = total("");
        List<UUID> mine = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            mine.add(dashFridge("page"));
        }
        UUID hot = dashFridge("page-hot");
        report(hot, ago(3), 9.0);

        assertThat(total("?status=NO_DATA")).isEqualTo(noDataBefore + 5);
        assertThat(total("")).isEqualTo(allBefore + 6);

        Set<String> seen = new HashSet<>();
        for (int page = 0;; page++) {
            JsonNode body = JSON.readTree(getAs("/api/v1/fridges?size=2&page=" + page, "logistics")
                    .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
            assertThat(body.get("items").size()).isLessThanOrEqualTo(2);
            for (JsonNode item : body.get("items")) {
                assertThat(seen.add(item.get("id").asString())).as("each fridge once").isTrue();
            }
            if (body.get("items").isEmpty() || seen.size() >= body.get("total").asLong()) {
                assertThat(seen).hasSize((int) body.get("total").asLong());
                break;
            }
        }
        mine.forEach(id -> assertThat(seen).contains(id.toString()));

        String excursions = getAs("/api/v1/fridges?status=EXCURSION&size=50", "logistics").andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(excursions).contains(hot.toString());
        for (JsonNode item : JSON.readTree(excursions).get("items")) {
            assertThat(item.get("status").asString()).isEqualTo("EXCURSION");
        }
    }

    private long total(String query) throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges" + query + (query.isEmpty() ? "?" : "&") + "size=1", "logistics")
                .andReturn().getResponse().getContentAsString()).get("total").asLong();
    }

    @Test
    void theSummaryCountsTheFleetByStatusAndTheOpenExcursions() throws Exception {
        // The status depends on the clock (a reading goes stale 60 s after it): the fleet of earlier tests would move
        // from one status to another between two HTTP calls. The two snapshots are taken at one fixed instant.
        Freshness at = new Freshness(Instant.now(), STALE);
        Overview before = dashboardPort.overview(at);
        UUID fine = dashFridge("sum-fine");
        UUID hot = dashFridge("sum-hot");
        UUID exceeded = dashFridge("sum-exceeded");
        UUID silentOpen = dashFridge("sum-silent-open");
        dashFridge("sum-never");
        report(fine, ago(5), 4.0);
        report(hot, ago(5), 8.0);
        report(exceeded, ago(100), 9.0);
        report(exceeded, ago(40), 9.0);
        report(silentOpen, ago(300), 9.0);

        Overview after = dashboardPort.overview(at);

        assertThat(after.fridges() - before.fridges()).isEqualTo(5);
        assertThat(after.inRange() - before.inRange()).isEqualTo(1);
        assertThat(after.excursion() - before.excursion()).isEqualTo(3);
        assertThat(after.noData() - before.noData()).isEqualTo(1);
        assertThat(after.silent() - before.silent()).isEqualTo(2);
        assertThat(after.openExcursions() - before.openExcursions()).isEqualTo(3);
        assertThat(after.openExceededAllowedTime() - before.openExceededAllowedTime()).isEqualTo(1);
        assertThat(after.startedLast24h() - before.startedLast24h()).isEqualTo(3);
        assertThat(after.inRange() + after.excursion() + after.noData()).as("the statuses add up")
                .isEqualTo(after.fridges());

        // The endpoint shows the same figures (at its own instant, so only what cannot move with the clock).
        JsonNode body = summary();
        assertThat(body.at("/byStatus/inRange").asLong() + body.at("/byStatus/excursion").asLong()
                + body.at("/byStatus/noData").asLong()).as("the statuses add up").isEqualTo(body.get("fridges").asLong());
        assertThat(body.get("fridges").asLong()).isGreaterThanOrEqualTo(after.fridges());
    }

    /** A demonstration must be told from a real excursion wherever the dashboard shows it (YAW-333). */
    @Test
    void everyReadOfTheDashboardSaysWhetherTheFridgeIsOfADemonstration() throws Exception {
        UUID real = dashFridge("flag-real");
        UUID demo = dashFridge("flag-demo", "RED_CELLS", "\"demo\":true");
        for (UUID fridge : List.of(real, demo)) {
            report(fridge, ago(20), 9.0);
            boolean expected = fridge.equals(demo);

            fridgeAs(fridge, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.demo").value(expected));
            getAs("/api/v1/fridges?size=50", "logistics").andExpect(status().isOk())
                    .andExpect(jsonPath("$.items[?(@.id=='%s')].demo".formatted(fridge)).value(expected));
            getAs("/api/v1/fridges/" + fridge + "/excursions", "logistics").andExpect(status().isOk())
                    .andExpect(jsonPath("$.items.length()").value(1))
                    .andExpect(jsonPath("$.items[0].demo").value(expected));
        }
    }

    private JsonNode summary() throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/summary", "logistics").andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON)).andReturn().getResponse()
                .getContentAsString());
    }

    @Test
    void anUnknownFridgeIs404AndABadIdOrParameterIs400WithAProblem() throws Exception {
        String bad = "https://yawar.ec/problems/invalid-request";
        fridgeAs(UUID.randomUUID(), "logistics").andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.type").value("https://yawar.ec/problems/fridge-not-found"))
                .andExpect(jsonPath("$.title").value("Refrigerador no encontrado"));
        getAs("/api/v1/fridges/not-a-uuid", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.type").value(bad)).andExpect(jsonPath("$.title").value("Datos no válidos"));
        getAs("/api/v1/fridges?status=BROKEN", "logistics").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.fields[0]").value("status"));
        getAs("/api/v1/fridges?status=in_range", "logistics").andExpect(status().isBadRequest());
        getAs("/api/v1/fridges?size=51", "logistics").andExpect(status().isBadRequest());
        getAs("/api/v1/fridges?size=0", "logistics").andExpect(status().isBadRequest());
        getAs("/api/v1/fridges?page=-1", "logistics").andExpect(status().isBadRequest());
        getAs("/api/v1/fridges?page=abc", "logistics").andExpect(status().isBadRequest());
    }

    @Test
    void onlyLogisticsReadsTheDashboard() throws Exception {
        UUID fridge = dashFridge("roles");
        for (String uri : List.of("/api/v1/fridges", "/api/v1/fridges/summary", "/api/v1/fridges/" + fridge)) {
            mvc.perform(get(uri)).andExpect(status().isUnauthorized());
            for (String other : List.of("donor", "hospital", "recruitment", "administrator", "auditor")) {
                getAs(uri, other).andExpect(status().isForbidden());
            }
            getAs(uri, "logistics").andExpect(status().isOk());
        }
    }
}
