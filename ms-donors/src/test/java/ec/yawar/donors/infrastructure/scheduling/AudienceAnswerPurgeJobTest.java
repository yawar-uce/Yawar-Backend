package ec.yawar.donors.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Clock;
import java.time.Duration;
import org.junit.jupiter.api.Test;

/** The retention of the audience answers can never be configured past what the hour allows. */
class AudienceAnswerPurgeJobTest {

    @Test
    void aRetentionThatCouldKeepTheIdsPastTheHourIsRefusedAtStartup() {
        assertThatThrownBy(() -> new AudienceAnswerPurgeJob(null, Clock.systemUTC(), Duration.ofMinutes(51)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("answer-retention");
        assertThatThrownBy(() -> new AudienceAnswerPurgeJob(null, Clock.systemUTC(), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("answer-retention");
    }

    @Test
    void fiftyMinutesAndZeroAreAccepted() {
        assertThatCode(() -> new AudienceAnswerPurgeJob(null, Clock.systemUTC(), Duration.ofMinutes(50)))
                .doesNotThrowAnyException();
        assertThatCode(() -> new AudienceAnswerPurgeJob(null, Clock.systemUTC(), Duration.ZERO))
                .doesNotThrowAnyException();
    }
}
