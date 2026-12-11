package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 4 (derived): given sensors that send garbage, when malformed or implausible messages arrive, then
 * each one is acknowledged and dropped (the broker does not redeliver it), counted, and the valid readings around
 * them are stored.
 */
class Yaw242Sc4AcceptanceIT extends AbstractPipelineIT {

    @Test
    void yaw242_sc4_malformedAndImplausibleReadingsAreDroppedAcknowledgedAndCounted() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant now = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        List<String> malformed = List.of(
                "not json, TOP-SECRET-PAYLOAD",
                "{\"ts\":\"" + now + "\"}",
                "{\"ts\":\"" + now + "\",\"temperature\":\"4.0\"}",
                "{\"ts\":\"" + now + "\",\"temperature\":4.0,\"extra\":true}");
        List<String> implausible = List.of(
                payload(now, 400.0),
                payload(now.plus(Duration.ofHours(2)), 4.0),
                payload(now.minus(Duration.ofDays(30)), 4.0));
        double malformedBefore = rejected("ingest", "MALFORMED_PAYLOAD");
        double hotBefore = rejected("ingest", "TEMPERATURE_OUT_OF_RANGE");
        double futureBefore = rejected("ingest", "TIMESTAMP_IN_FUTURE");
        double oldBefore = rejected("ingest", "TIMESTAMP_TOO_OLD");

        for (String payload : malformed) {
            publish(fridge, payload);
        }
        for (String payload : implausible) {
            publish(fridge, payload);
        }
        publish(fridge, payload(now.minusSeconds(5), 4.0));
        awaitReadings(fridge, 1);

        // Reconnecting with the same persistent session returns every message that was not acknowledged: none comes
        // back, so the counters do not move after this valid reading is stored behind them.
        reconnectIngestor();
        publish(fridge, payload(now.minusSeconds(4), 4.1));
        awaitReadings(fridge, 2);

        assertThat(rejected("ingest", "MALFORMED_PAYLOAD") - malformedBefore).isEqualTo(malformed.size());
        assertThat(rejected("ingest", "TEMPERATURE_OUT_OF_RANGE") - hotBefore).isEqualTo(1);
        assertThat(rejected("ingest", "TIMESTAMP_IN_FUTURE") - futureBefore).isEqualTo(1);
        assertThat(rejected("ingest", "TIMESTAMP_TOO_OLD") - oldBefore).isEqualTo(1);
        // Dropped means never stored.
        assertThat(readings(fridge)).isEqualTo(2);
    }
}
