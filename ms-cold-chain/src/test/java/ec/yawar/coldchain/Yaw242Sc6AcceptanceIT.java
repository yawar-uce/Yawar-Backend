package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 6 (HU-14 sc. 2 spirit, YAW-DOC-07 §9.5 "Kafka does not respond: stop acknowledging MQTT"; derived):
 * given that Kafka does not respond for longer than the receive window of the MQTT session (10 messages), when sensors
 * keep publishing, then nothing is stored and nothing is lost, and when Kafka answers again, with no reconnection of
 * the ingestor by anybody, every reading is stored exactly once.
 *
 * <p>The REAL Kafka container is frozen (docker pause) and resumed: no mock decides when the broker fails.
 */
class Yaw242Sc6AcceptanceIT extends AbstractPipelineIT {

    private static final int READINGS = 40;      // four times the receive-maximum of 10

    @Test
    void yaw242_sc6_whenKafkaDoesNotRespondForLongerThanTheReceiveWindowNothingIsLostAndNoReconnectIsNeeded()
            throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant first = Instant.now().minusSeconds(300).truncatedTo(ChronoUnit.SECONDS);
        double storedBefore = counter("coldchain.readings.stored");
        double retriesBefore = counter("coldchain.ingest.publish.retries");
        List<Instant> sent = new ArrayList<>();

        pauseKafka();
        try {
            for (int i = 0; i < READINGS; i++) {
                Instant at = first.plusSeconds(i);
                sent.add(at);
                publish(fridge, payload(at, 4.0 + (i % 10) / 10.0));
            }
            // The ingestor holds the first message and retries it: it is not acknowledged, so the others wait at the broker.
            Awaitility.await().atMost(Duration.ofSeconds(30))
                    .until(() -> counter("coldchain.ingest.publish.retries") > retriesBefore + 2);
            assertThat(readings(fridge)).isZero();
            Awaitility.await().atMost(Duration.ofSeconds(10))
                    .untilAsserted(() -> assertThat(meters.get("coldchain.ingest.publish.stalled.seconds").gauge().value())
                            .isGreaterThanOrEqualTo(0));
        } finally {
            resumeKafka();
        }

        awaitReadings(fridge, READINGS, Duration.ofSeconds(90));
        assertThat(timesOf(fridge)).containsExactlyElementsOf(sent);
        // Stored exactly once: the counter of new rows moved by the number of readings, not more.
        assertThat(counter("coldchain.readings.stored") - storedBefore).isEqualTo(READINGS);
        Awaitility.await().atMost(Duration.ofSeconds(10))
                .untilAsserted(() -> assertThat(meters.get("coldchain.ingest.publish.stalled.seconds").gauge().value())
                        .isZero());
    }

    private double counter(String name) {
        try {
            return meters.get(name).counter().count();
        } catch (io.micrometer.core.instrument.search.MeterNotFoundException e) {
            return 0;
        }
    }
}
