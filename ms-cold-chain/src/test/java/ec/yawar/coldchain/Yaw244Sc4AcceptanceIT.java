package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * YAW-244 scenario 4 (derived from HU-14 and RF-29, the recovery): given a fridge in excursion, when a reading comes back
 * in range, then the dashboard says IN_RANGE with no open excursion, the excursion appears in the history as CLOSED with
 * its duration, and the open excursions of the summary go down by one.
 */
class Yaw244Sc4AcceptanceIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private long openExcursions() throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/summary", "logistics").andReturn().getResponse().getContentAsString())
                .get("openExcursions").asLong();
    }

    @Test
    void yaw244_sc4_aRecoveredFridgeIsInRangeAndItsExcursionIsClosedInTheHistory() throws Exception {
        UUID fridge = dashFridge("sc4");
        long openBefore = openExcursions();
        Instant start = Instant.now().minusSeconds(50).truncatedTo(ChronoUnit.MILLIS);
        report(fridge, start, 9.0);
        fridgeAs(fridge, "logistics").andExpect(jsonPath("$.status").value("EXCURSION"));
        assertThat(openExcursions() - openBefore).isEqualTo(1);

        report(fridge, start.plusSeconds(45), 4.0);

        fridgeAs(fridge, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("IN_RANGE"))
                .andExpect(jsonPath("$.openExcursion").doesNotExist())
                .andExpect(jsonPath("$.lastReading.temperature").value(4.0));
        assertThat(openExcursions() - openBefore).isZero();
        JsonNode history = JSON.readTree(getAs("/api/v1/fridges/" + fridge + "/excursions", "logistics")
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString());
        assertThat(history.get("total").asLong()).isEqualTo(1);
        JsonNode closed = history.get("items").get(0);
        assertThat(closed.get("status").asString()).isEqualTo("CLOSED");
        assertThat(closed.get("durationSeconds").asLong()).isEqualTo(45);
        assertThat(Instant.parse(closed.get("startedAt").asString())).isEqualTo(start);
        assertThat(Instant.parse(closed.get("endedAt").asString())).isEqualTo(start.plusSeconds(45));
        getAs("/api/v1/fridges/" + fridge + "/excursions?status=OPEN", "logistics")
                .andExpect(jsonPath("$.total").value(0));
    }
}
