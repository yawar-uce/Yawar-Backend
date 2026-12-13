package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.Overview;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YAW-244 scenario 6 (derived from HU-14 and RF-33's spirit, "quick decisions"): given a fleet with fridges in range, in
 * excursion, with the allowed time exceeded, silent and never reported, when logistics opens the summary, then it gets the
 * counts by status, the silent sensors, the open excursions (and how many exceeded the allowed time) and the excursions of
 * the last 24 hours, and the statuses add up to the fridges.
 */
class Yaw244Sc6AcceptanceIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private JsonNode summary() throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/summary", "logistics").andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
    }


    @Test
    void yaw244_sc6_theSummaryCountsTheFleetByStatusAndTheOpenExcursions() throws Exception {
        // The status depends on the clock (a reading goes stale 60 s after it), and the fleet holds the fixtures of other
        // tests: two HTTP calls could see one of them change status in between. The counts are compared at one instant.
        Freshness at = new Freshness(Instant.now(), Duration.ofSeconds(60));
        Overview before = dashboardPort.overview(at);
        UUID fine = dashFridge("sc6-fine");
        UUID warm = dashFridge("sc6-warm");
        UUID spoiled = dashFridge("sc6-spoiled");
        UUID silentWarm = dashFridge("sc6-silent-warm");
        UUID quiet = dashFridge("sc6-quiet");
        dashFridge("sc6-never");
        Instant now = Instant.now();
        report(fine, now.minusSeconds(4), 4.0);
        report(warm, now.minusSeconds(4), 7.5);
        report(spoiled, now.minusSeconds(100), 9.0);
        report(spoiled, now.minusSeconds(40), 9.0);
        report(silentWarm, now.minusSeconds(500), 9.0);
        report(quiet, now.minusSeconds(500), 4.0);

        Overview after = dashboardPort.overview(at);

        assertThat(after.fridges() - before.fridges()).isEqualTo(6);
        assertThat(after.inRange() - before.inRange()).isEqualTo(1);
        assertThat(after.excursion() - before.excursion()).isEqualTo(3);
        assertThat(after.noData() - before.noData()).isEqualTo(2);
        assertThat(after.silent() - before.silent()).isEqualTo(3);
        assertThat(after.openExcursions() - before.openExcursions()).isEqualTo(3);
        assertThat(after.openExceededAllowedTime() - before.openExceededAllowedTime()).isEqualTo(1);
        assertThat(after.startedLast24h() - before.startedLast24h()).isEqualTo(3);
        assertThat(after.inRange() + after.excursion() + after.noData()).isEqualTo(after.fridges());
        // The endpoint answers with the same shape.
        JsonNode body = summary();
        assertThat(body.at("/byStatus/inRange").asLong() + body.at("/byStatus/excursion").asLong()
                + body.at("/byStatus/noData").asLong()).isEqualTo(body.get("fridges").asLong());
        assertThat(body.get("generatedAt").asString()).isNotBlank();
    }
}
