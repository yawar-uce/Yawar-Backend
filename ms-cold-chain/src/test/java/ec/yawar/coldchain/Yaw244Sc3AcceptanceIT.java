package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.json.JsonMapper;

/**
 * YAW-244 scenario 3 (derived from RF-29, RF-30 and RF-31; ADR-049 "an excursion whose sensor goes silent stays OPEN"):
 * given a fridge that went out of range and then stopped reporting, when staff open the dashboard, then it is still an
 * EXCURSION (silent, with the open excursion and how long it has lasted), never NO_DATA, and the summary counts it both as
 * an open excursion and as a silent sensor.
 */
class Yaw244Sc3AcceptanceIT extends AbstractDashboardIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private long openExcursions() throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/summary", "logistics").andReturn().getResponse().getContentAsString())
                .get("openExcursions").asLong();
    }

    private long silent() throws Exception {
        return JSON.readTree(getAs("/api/v1/fridges/summary", "logistics").andReturn().getResponse().getContentAsString())
                .get("silent").asLong();
    }

    @Test
    void yaw244_sc3_aFridgeThatWentWarmAndThenSilentStaysAnExcursion() throws Exception {
        long openBefore = openExcursions();
        long silentBefore = silent();
        UUID fridge = dashFridge("sc3");
        Instant started = Instant.now().minusSeconds(900);
        report(fridge, started, 9.0);
        report(fridge, started.plusSeconds(60), 9.5);

        fridgeAs(fridge, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("EXCURSION"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.openExcursion.id").isNotEmpty())
                .andExpect(jsonPath("$.openExcursion.exceededAllowedTime").value(true))
                .andExpect(jsonPath("$.openExcursion.durationSeconds").value(org.hamcrest.Matchers.greaterThanOrEqualTo(899)))
                .andExpect(jsonPath("$.lastReading.temperature").value(9.5));
        assertThat(openExcursions() - openBefore).isEqualTo(1);
        assertThat(silent() - silentBefore).isEqualTo(1);
    }
}
