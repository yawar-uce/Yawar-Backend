package ec.yawar.campaigns.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.campaigns.application.port.InvitationCommands;
import ec.yawar.campaigns.application.port.Invitations;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DataAccessResourceFailureException;

/**
 * The scheduled purge of the invitation commands (YAW-409): what left more than the retention ago is deleted, a
 * failure never stops the next run, and a retention that would let a donor id outlive the hour stops the service.
 */
class InvitationCommandPurgeJobTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");

    private static final Duration A_DAY = Duration.ofHours(24);

    private final InvitationCommands commands = mock(InvitationCommands.class);
    private final Invitations invitations = mock(Invitations.class);
    private final Clock clock = Clock.fixed(NOW, ZoneOffset.UTC);

    private InvitationCommandPurgeJob job(Duration retention) {
        return job(retention, A_DAY);
    }

    private InvitationCommandPurgeJob job(Duration retention, Duration idRetention) {
        return new InvitationCommandPurgeJob(commands, invitations, clock, retention, idRetention);
    }

    @Test
    void eachRunForgetsTheIdsOfTheInvitationsOfTheDayBefore() {
        when(invitations.forgetIds(any())).thenReturn(2);

        job(Duration.ofMinutes(30)).run();

        verify(invitations).forgetIds(NOW.minus(A_DAY));
    }

    @Test
    void theIdsAreForgottenEvenWhenTheCommandsCouldNotBePurged() {
        when(commands.purgePublished(any())).thenThrow(new DataAccessResourceFailureException("down"));

        assertThatCode(job(Duration.ofMinutes(30), Duration.ofHours(6))::run).doesNotThrowAnyException();

        verify(invitations).forgetIds(NOW.minus(Duration.ofHours(6)));
    }

    @Test
    void anIdRetentionOverADayStopsTheService() {
        assertThatThrownBy(() -> job(Duration.ofMinutes(30), A_DAY.plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("id-retention");
        assertThatThrownBy(() -> job(Duration.ofMinutes(30), Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("id-retention");
        assertThatCode(() -> job(Duration.ofMinutes(30), A_DAY)).doesNotThrowAnyException();
    }

    @Test
    void eachRunDeletesWhatLeftMoreThanTheRetentionAgo() {
        when(commands.purgePublished(any())).thenReturn(3);

        job(Duration.ofMinutes(30)).run();

        verify(commands).purgePublished(NOW.minus(Duration.ofMinutes(30)));
    }

    @Test
    void theRetentionIsCountedBackFromTheInstantGiven() {
        when(commands.purgePublished(NOW.plusSeconds(60).minus(Duration.ofMinutes(20)))).thenReturn(4);

        assertThat(job(Duration.ofMinutes(20)).purge(NOW.plusSeconds(60))).isEqualTo(4);
    }

    @Test
    void aFailureIsLoggedAndTheNextRunTriesAgain() {
        when(commands.purgePublished(any())).thenThrow(new DataAccessResourceFailureException("down")).thenReturn(1);
        InvitationCommandPurgeJob job = job(Duration.ofMinutes(30));

        assertThatCode(job::run).doesNotThrowAnyException();
        assertThatCode(job::run).doesNotThrowAnyException();

        verify(commands, times(2)).purgePublished(any());
    }

    @Test
    void aRetentionThatLetsADonorIdOutliveTheHourStopsTheService() {
        assertThatThrownBy(() -> job(Duration.ofMinutes(50).plusSeconds(1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("command-retention");
        assertThatThrownBy(() -> job(Duration.ofSeconds(-1)))
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("command-retention");
        assertThatCode(() -> job(Duration.ofMinutes(50))).doesNotThrowAnyException();
        assertThatCode(() -> job(Duration.ZERO)).doesNotThrowAnyException();
    }
}
