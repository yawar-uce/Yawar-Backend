package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doCallRealMethod;
import static org.mockito.Mockito.doThrow;

import ec.yawar.coldchain.application.ExcursionEvents;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/**
 * YAW-243 scenario 6 (outbox in the same transaction, YAW-DOC-07 s9.2; derived): given that writing an event fails,
 * when the readings of the excursion are processed, then nothing is kept (neither readings, nor the excursion row, nor
 * a half message), so the redelivery of the batch detects the excursion and publishes it once. It holds for the alert
 * event and for the one that asks for the quarantine.
 */
class Yaw243Sc6AcceptanceIT extends AbstractExcursionIT {

    @Test
    void yaw243_sc6_aFailureWritingTheAlertEventRollsEverythingBackAndTheRedeliveryRecoversIt() {
        UUID fridge = fridge();
        doThrow(new IllegalStateException("outbox unavailable")).when(excursionEvents).started(any());

        assertThatThrownBy(() -> process(fridge, 0, 8.0, 20, 8.2, 40, 8.4)).isInstanceOf(RuntimeException.class);

        assertThat(readings(fridge)).isZero();
        assertThat(excursions(fridge)).isEmpty();
        assertThat(outbox("coldchain.excursion.started", fridge)).isZero();

        doCallRealMethod().when(excursionEvents).started(any());
        process(fridge, 0, 8.0, 20, 8.2, 40, 8.4);

        assertThat(readings(fridge)).isEqualTo(3);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox("coldchain.excursion.started", fridge)).isEqualTo(1);
        assertThat(outbox("coldchain.excursion.detected", fridge)).isEqualTo(1);
    }

    @Test
    void yaw243_sc6_aFailureWritingTheQuarantineEventKeepsTheExcursionUnmarkedSoTheRedeliveryPublishesIt() {
        UUID fridge = fridge();
        process(fridge, 0, 8.0, 20, 8.2);
        doThrow(new IllegalStateException("outbox unavailable")).when(excursionEvents).detected(any());

        assertThatThrownBy(() -> process(fridge, 40, 8.4)).isInstanceOf(RuntimeException.class);

        assertThat(readings(fridge)).isEqualTo(2);
        assertThat(jdbc.sql("SELECT exceeded_at IS NULL FROM excursion WHERE fridge_id = ?").param(fridge)
                .query(Boolean.class).single()).isTrue();
        assertThat(outbox("coldchain.excursion.detected", fridge)).isZero();

        doCallRealMethod().when(excursionEvents).detected(any());
        process(fridge, 40, 8.4);

        assertThat(readings(fridge)).isEqualTo(3);
        assertThat(outbox("coldchain.excursion.detected", fridge)).isEqualTo(1);
    }
}
