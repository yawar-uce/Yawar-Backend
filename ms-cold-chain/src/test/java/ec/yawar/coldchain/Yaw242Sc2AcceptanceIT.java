package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;

import ec.yawar.coldchain.application.RawReading;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 2 (YAW-DOC-07 §10.1, QA "same event three times"; derived): given a reading, when MQTT delivers it
 * three times (QoS 1 redelivery) and Kafka replays it, then the time series holds one row for it.
 */
class Yaw242Sc2AcceptanceIT extends AbstractPipelineIT {

    @Test
    void yaw242_sc2_theSameReadingDeliveredThreeTimesAndReplayedIsOneRow() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant at = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.MILLIS);
        String same = payload(at, 3.9);

        publish(fridge, same);
        publish(fridge, same);
        publish(fridge, same);
        // A replay of the Kafka record (the offset was not committed, or a consumer group was reset).
        readingStream.publish(new RawReading(fridge, same.getBytes()));
        // Everything of this fridge goes through one partition in order: when the sentinel is stored, the copies
        // before it have been processed.
        Instant sentinelAt = at.plusSeconds(1);
        publish(fridge, payload(sentinelAt, 4.0));

        awaitReadings(fridge, 2);
        assertThat(timesOf(fridge)).containsExactly(at, sentinelAt);
        assertThat(jdbc.sql("SELECT count(*) FROM reading WHERE sensor_id = ? AND ts = ?").params(fridge,
                java.sql.Timestamp.from(at)).query(Long.class).single()).isEqualTo(1);
        org.mockito.Mockito.verify(readingStream, org.mockito.Mockito.atLeast(5)).publish(any());
    }
}
