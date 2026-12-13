package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/**
 * YAW-243 scenario 4 (RF-29, ADR-049 "returning into range closes it with its duration"; derived): given an open
 * excursion, when the fridge is back in range, then it is closed at the first reading back, ExcursionClosed carries the
 * duration and the extremes, and a repeated or late reading does not close it twice.
 */
class Yaw243Sc4AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc4_comingBackInRangeClosesTheExcursionOnceWithItsDuration() {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.closed");
        process(fridge, 0, 7.0, 30, 9.0, 60, 8.0);

        process(fridge, 90, 5.5, 100, 4.0);
        process(fridge, 90, 5.5, 110, 4.1);
        process(fridge, 75, 8.8);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        assertThat(instant(excursions(fridge).get(0).get("ended_at"))).isEqualTo(at(90));
        List<JsonNode> messages = exactly(queue, fridge, 1);
        assertThat(messages).hasSize(1);
        JsonNode payload = messages.get(0).get("payload");
        assertThat(payload.get("durationSeconds").asLong()).isEqualTo(90);
        assertThat(payload.get("maxTemperature").asDouble()).isEqualTo(9.0);
        assertThat(payload.get("minTemperature").asDouble()).isEqualTo(7.0);
        assertThat(payload.get("exceededAllowedTime").asBoolean()).isTrue();
    }
}
