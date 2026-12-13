package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YAW-244 scenario 5 (derived from RF-28 and RF-29, "review what happened"): given a fridge with two weeks of excursions,
 * when logistics asks for the history of a period, a status and a page, then it gets only those, newest first, a page at
 * a time with the real total, and the request is bounded (at most 50 per page, at most 366 days).
 */
class Yaw244Sc5AcceptanceIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    @Test
    void yaw244_sc5_theHistoryIsFilteredByPeriodAndStatusAndPaged() throws Exception {
        UUID fridge = dashFridge("sc5");
        Instant[] starts = new Instant[6];
        for (int i = 0; i < 6; i++) {
            starts[i] = Instant.now().minus(13 - 2 * i, ChronoUnit.DAYS).truncatedTo(ChronoUnit.SECONDS);
            report(fridge, starts[i], 9.0);
            report(fridge, starts[i].plusSeconds(15), 4.0);
        }
        String base = "/api/v1/fridges/" + fridge + "/excursions";

        // Everything in the default 30 days, newest first, two per page.
        JsonNode firstPage = JSON.readTree(getAs(base + "?size=2", "logistics").andExpect(status().isOk()).andReturn()
                .getResponse().getContentAsString());
        assertThat(firstPage.get("total").asLong()).isEqualTo(6);
        assertThat(firstPage.get("items")).hasSize(2);
        assertThat(Instant.parse(firstPage.get("items").get(0).get("startedAt").asString())).isEqualTo(starts[5]);
        // A period: from the third to the fifth, the end excluded.
        JsonNode window = JSON.readTree(getAs(base + "?from=" + starts[2] + "&to=" + starts[4], "logistics")
                .andReturn().getResponse().getContentAsString());
        assertThat(window.get("total").asLong()).isEqualTo(2);
        assertThat(Instant.parse(window.get("items").get(0).get("startedAt").asString())).isEqualTo(starts[3]);
        assertThat(Instant.parse(window.get("items").get(1).get("startedAt").asString())).isEqualTo(starts[2]);
        // The state, and the last page.
        assertThat(JSON.readTree(getAs(base + "?status=OPEN", "logistics").andReturn().getResponse().getContentAsString())
                .get("total").asLong()).isZero();
        JsonNode lastPage = JSON.readTree(getAs(base + "?size=4&page=1", "logistics").andReturn().getResponse()
                .getContentAsString());
        assertThat(lastPage.get("items")).hasSize(2);
        assertThat(lastPage.get("total").asLong()).isEqualTo(6);
        // Bounded.
        getAs(base + "?size=51", "logistics").andExpect(status().isBadRequest());
        getAs(base + "?from=2020-01-01T00:00:00Z&to=2026-01-01T00:00:00Z", "logistics").andExpect(status().isBadRequest());
    }
}
