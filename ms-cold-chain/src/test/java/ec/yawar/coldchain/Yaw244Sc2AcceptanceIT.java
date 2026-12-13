package ec.yawar.coldchain;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-244 scenario 2 (derived from HU-16 scenario 1 and RF-31): given a sensor that stopped reporting, when the staleness
 * limit has passed, then the dashboard says NO_DATA (not "in range": that would be a false sense of normality), marks the
 * sensor as silent and still shows the last temperature and when it was measured. A fridge that never reported is NO_DATA
 * too, with no last reading.
 */
class Yaw244Sc2AcceptanceIT extends AbstractDashboardIT {

    @Test
    void yaw244_sc2_aSilentSensorIsNoDataNeverInRange() throws Exception {
        UUID quiet = dashFridge("sc2-quiet");
        UUID never = dashFridge("sc2-never");
        UUID reporting = dashFridge("sc2-reporting");
        Instant lastSeen = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MILLIS);
        report(quiet, lastSeen, 4.0);
        report(reporting, Instant.now().minusSeconds(3).truncatedTo(ChronoUnit.MILLIS), 4.0);

        fridgeAs(quiet, "logistics").andExpect(status().isOk()).andExpect(jsonPath("$.status").value("NO_DATA"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.lastReading.temperature").value(4.0))
                .andExpect(jsonPath("$.lastReading.measuredAt").value(lastSeen.toString()))
                .andExpect(jsonPath("$.openExcursion").doesNotExist());
        fridgeAs(never, "logistics").andExpect(jsonPath("$.status").value("NO_DATA"))
                .andExpect(jsonPath("$.silent").value(true)).andExpect(jsonPath("$.lastReading").doesNotExist());
        fridgeAs(reporting, "logistics").andExpect(jsonPath("$.status").value("IN_RANGE"))
                .andExpect(jsonPath("$.silent").value(false));
        getAs("/api/v1/fridges?status=NO_DATA&size=50", "logistics").andExpect(status().isOk())
                .andExpect(jsonPath("$.items[?(@.id=='" + quiet + "')].silent").value(true))
                .andExpect(jsonPath("$.items[?(@.id=='" + reporting + "')]").isEmpty());
    }
}
