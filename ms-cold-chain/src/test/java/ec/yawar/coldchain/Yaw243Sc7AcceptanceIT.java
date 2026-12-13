package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-243 scenario 7 (derived from ADR-049 "readings can arrive out of order"): given sensor readings that reach the
 * broker out of order over MQTT, when the excursion is over, then there is one excursion, started once and closed once,
 * and a reading that is delivered long after does not open a second one. Which batch a reading lands in is not
 * deterministic, so the quarantine event (it needs the run to last 30 s as seen by the readings that were there) may
 * or may not be published; at most once, whatever the order.
 */
class Yaw243Sc7AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc7_readingsOutOfOrderAndLateGiveOneExcursionClosedOnce() throws Exception {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.#");
        Instant t = T;

        for (long[] reading : new long[][] {{50, 83}, {0, 40}, {30, 82}, {20, 81}, {60, 45}, {40, 82}, {10, 80}}) {
            publish(fridge, payload(t.plusSeconds(reading[0]), reading[1] / 10.0));
        }
        awaitReadings(fridge, 7);
        publish(fridge, payload(t.plusSeconds(35), 8.5));
        awaitReadings(fridge, 8);

        List<JsonNode> messages = exactly(queue, fridge, 2);
        assertThat(messages).extracting(m -> m.get("eventType").asString())
                .containsOnlyOnce("coldchain.excursion.started", "coldchain.excursion.closed")
                .doesNotHaveDuplicates();
        assertThat(outbox("coldchain.excursion.detected", fridge)).isLessThanOrEqualTo(1);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        assertThat(instant(excursions(fridge).get(0).get("ended_at"))).isEqualTo(t.plusSeconds(60));
    }
}
