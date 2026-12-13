package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-242 scenario 3 (YAW-DOC-07 §7.3.5, the processor orders by the sensor's timestamp; derived): given readings
 * that arrive out of order, and one that arrives days late (a sensor that buffered offline), when they are
 * published, then all are stored and the series is ordered by the sensor's time, not by arrival.
 */
class Yaw242Sc3AcceptanceIT extends AbstractPipelineIT {

    @Test
    void yaw242_sc3_outOfOrderAndLateReadingsAreAllStoredInSensorTimeOrder() throws Exception {
        UUID fridge = UUID.randomUUID();
        Instant base = Instant.now().minusSeconds(600).truncatedTo(ChronoUnit.MILLIS);
        Instant threeDaysLate = base.minus(3, ChronoUnit.DAYS);
        List<Instant> arrival = List.of(base.plusSeconds(30), base.plusSeconds(10), threeDaysLate,
                base.plusSeconds(20), base);

        for (Instant at : arrival) {
            publish(fridge, payload(at, 4.0));
        }

        awaitReadings(fridge, 5);
        assertThat(timesOf(fridge)).containsExactly(threeDaysLate, base, base.plusSeconds(10), base.plusSeconds(20),
                base.plusSeconds(30));
    }
}
