package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 1 (RF-28, HU-14 sc. 1; derived, the documents give no Gherkin for the pipeline): given a fridge
 * whose sensor reports 4.2 degrees, when the reading is published to {@code yawar/coldchain/{fridgeId}/temp}, then it
 * goes through Kafka and is stored in the time series with the sensor's own timestamp.
 */
class Yaw242Sc1AcceptanceIT extends AbstractPipelineIT {

    @Test
    void yaw242_sc1_aPublishedReadingIsStoredInTheTimeSeriesWithItsOwnTimestamp() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant measuredAt = Instant.now().minusSeconds(30).truncatedTo(ChronoUnit.MILLIS);

        publish(fridge, payload(measuredAt, 4.2));

        awaitReadings(fridge, 1);
        Map<String, Object> row = jdbc.sql("SELECT ts, temperature FROM reading WHERE sensor_id = ?").param(fridge)
                .query().singleRow();
        assertThat(((java.sql.Timestamp) row.get("ts")).toInstant()).isEqualTo(measuredAt);
        assertThat(row).containsEntry("temperature", 4.2);
    }
}
