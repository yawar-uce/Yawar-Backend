package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * YAW-244 scenario 1 (derived from HU-14 scenario 1 and RF-29): given a red-cell fridge whose sensor reports 8 degrees,
 * when the reading arrives over MQTT, then the logistics dashboard shows the fridge as EXCURSION with its open
 * excursion and the 8 degrees, within 30 seconds of the reading being sent. Before it, the same fridge was IN_RANGE.
 */
class Yaw244Sc1AcceptanceIT extends AbstractDashboardIT {

    @Test
    void yaw244_sc1_aReadingOutOfRangeShowsOnTheDashboardAsAnExcursionWithin30Seconds() throws Exception {
        UUID fridge = dashFridge("sc1");
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);

        publish(fridge, payload(now.minusSeconds(5), 4.0));
        Awaitility.await().atMost(Duration.ofSeconds(30)).untilAsserted(
                () -> fridgeAs(fridge, "logistics").andExpect(jsonPath("$.status").value("IN_RANGE")));
        fridgeAs(fridge, "logistics").andExpect(jsonPath("$.openExcursion").doesNotExist());

        Instant sent = Instant.now();
        publish(fridge, payload(now, 8.0));
        Awaitility.await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(200)).untilAsserted(
                () -> fridgeAs(fridge, "logistics").andExpect(status().isOk())
                        .andExpect(jsonPath("$.status").value("EXCURSION")));
        Duration latency = Duration.between(sent, Instant.now());

        assertThat(latency).isLessThan(Duration.ofSeconds(30));
        fridgeAs(fridge, "logistics").andExpect(jsonPath("$.lastReading.temperature").value(8.0))
                .andExpect(jsonPath("$.lastReading.measuredAt").value(now.toString()))
                .andExpect(jsonPath("$.openExcursion.startedAt").value(now.toString()))
                .andExpect(jsonPath("$.openExcursion.exceededAllowedTime").value(false))
                .andExpect(jsonPath("$.silent").value(false));
        // The list the staff opens says the same, and can be narrowed to the fridges that need attention.
        getAs("/api/v1/fridges?status=EXCURSION&size=50", "logistics").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + fridge + "')].status").value("EXCURSION"));
    }
}
