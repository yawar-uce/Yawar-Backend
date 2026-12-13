package ec.yawar.coldchain;

import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 9 (RF-28, YAW-DOC-07 s7.3.5 GET /fridges/{id}/readings?from&amp;to; derived): given a fridge whose
 * sensor publishes over MQTT, when logistics asks for a period, then the readings come back in time order, and a donor
 * cannot read them.
 */
class Yaw242Sc9AcceptanceIT extends AbstractFridgeApiIT {

    @Test
    void yaw242_sc9_logisticsReadsThePublishedReadingsOfAPeriodAndADonorCannot() throws Exception {
        UUID fridge = fridge();
        Instant base = Instant.now().minus(Duration.ofMinutes(10)).truncatedTo(ChronoUnit.SECONDS);
        // The sensor publishes over MQTT, out of order; the API answers in sensor-time order.
        publish(fridge, payload(base.plusSeconds(20), 4.4));
        publish(fridge, payload(base, 4.0));
        publish(fridge, payload(base.plusSeconds(10), 4.2));
        awaitReadings(fridge, 3);

        readings(fridge, "?from=" + base + "&to=" + base.plusSeconds(30), "logistics").andExpect(status().isOk())
                .andExpect(jsonPath("$.total").value(3))
                .andExpect(jsonPath("$.readings[0].measuredAt").value(base.toString()))
                .andExpect(jsonPath("$.readings[1].temperature").value(4.2))
                .andExpect(jsonPath("$.readings[2].temperature").value(4.4));
        readings(fridge, "?from=" + base + "&to=" + base.plusSeconds(30), "donor").andExpect(status().isForbidden());
    }
}
