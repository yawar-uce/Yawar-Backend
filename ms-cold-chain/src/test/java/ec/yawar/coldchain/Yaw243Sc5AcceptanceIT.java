package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-243 scenario 5 (RF-30 "when the excursion exceeds the allowed time", ADR-049; derived): given a door that is
 * opened and closed, when the temperature leaves the range only briefly, or flaps around the limit, then each of those
 * is an excursion that is alerted (RF-29) and closed, but none exceeds the allowed time, so nothing asks ms-inventory to
 * quarantine units for a blip.
 */
class Yaw243Sc5AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc5_aBlipOrFlappingAroundTheLimitIsAlertedButNeverQuarantines() {
        UUID fridge = fridge();
        String queue = bind("coldchain.excursion.detected");

        // A door left open for 25 s, then closed; then six seconds above the limit now and then.
        process(fridge, 0, 4.0, 10, 7.5, 25, 7.8, 35, 5.0);
        process(fridge, 45, 6.5, 55, 5.5, 65, 6.4, 75, 5.5, 85, 6.2, 95, 5.0);

        assertThat(excursions(fridge)).hasSize(4).allSatisfy(e -> assertThat(e).containsEntry("status", "CLOSED"));
        assertThat(outbox("coldchain.excursion.started", fridge)).isEqualTo(4);
        assertThat(outbox("coldchain.excursion.closed", fridge)).isEqualTo(4);
        assertThat(outbox("coldchain.excursion.detected", fridge)).isZero();
        assertThat(messagesOf(queue, fridge, 1, 2_000)).isEmpty();
    }
}
