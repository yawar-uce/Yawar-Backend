package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-243 scenario 8 (RF-30, HU-15 "all units become quarantined"; YAW-DOC-07 §9.5 "alerts delayed, no loss"; derived):
 * given that the ingestion lagged and the readings of an excursion reach the processor an hour late, when they are
 * processed, then the excursion is still recorded and both events are still published, flagged {@code detectedLate},
 * so ms-inventory still quarantines and only the alert (n8n) is worded as late or suppressed.
 */
class Yaw243Sc8AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc8_anExcursionThatReachesTheProcessorAnHourLateIsStillRecordedAndPublishedFlaggedLate()
            throws Exception {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.#");
        Instant anHourAgo = Instant.now().minus(1, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);

        publish(fridge, payload(anHourAgo, 4.0));
        publish(fridge, payload(anHourAgo.plusSeconds(10), 8.0));
        publish(fridge, payload(anHourAgo.plusSeconds(45), 8.3));

        List<JsonNode> messages = exactly(queue, fridge, 2);

        assertThat(messages).extracting(m -> m.get("eventType").asString())
                .containsExactlyInAnyOrder("coldchain.excursion.started", "coldchain.excursion.detected");
        assertThat(messages).allSatisfy(m -> assertThat(m.at("/payload/detectedLate").asBoolean()).isTrue());
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "OPEN");
        assertThat(instant(excursions(fridge).get(0).get("started_at"))).isEqualTo(anHourAgo.plusSeconds(10));
    }
}
