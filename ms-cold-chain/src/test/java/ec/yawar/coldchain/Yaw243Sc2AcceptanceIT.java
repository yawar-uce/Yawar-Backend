package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.UUID;
import org.awaitility.Awaitility;
import org.junit.jupiter.api.Test;

/**
 * YAW-243 scenario 2 (HU-14 scenario 2; derived): given that no other service consumes the excursion (ms-inventory is
 * down, or does not exist yet), when the excursion occurs, then it is still recorded and its events are still published:
 * detection depends only on ms-cold-chain's own database and the outbox, never on a consumer or a call to another
 * service (C-02).
 */
class Yaw243Sc2AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc2_theExcursionIsRecordedAndPublishedWithNoConsumerAround() {
        UUID fridge = fridge();
        // Nothing is bound to the routing key: every queue of the broker is somebody else's business.

        process(fridge, 0, 8.0, 20, 8.2, 40, 8.4);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox("coldchain.excursion.started", fridge)).isEqualTo(1);
        assertThat(outbox("coldchain.excursion.detected", fridge)).isEqualTo(1);
        // The relay hands the message to the broker on its own, with no consumer in the picture.
        Awaitility.await().atMost(Duration.ofSeconds(30)).until(() -> allPublished(fridge));
    }
}
