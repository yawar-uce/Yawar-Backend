package ec.yawar.analytics.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.publication.PublicationRelay;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;

class PublicationScheduleTest {

    private final PublicationRelay relay = mock(PublicationRelay.class);
    private final PublicationSchedule schedule = new PublicationSchedule(relay);

    @Test
    void everyRoundRunsTheRelay() {
        schedule.round();
        schedule.round();

        verify(relay, times(2)).relay();
    }

    @Test
    void aRoundThatCannotReachTheDatabaseIsLeftForTheNextOne() {
        when(relay.relay()).thenThrow(new AnalyticsUnavailableException("down", null));

        assertThatCode(schedule::round).doesNotThrowAnyException();

        verify(relay).relay();
    }

    @Test
    void itRunsEveryFifteenSecondsUnlessConfigured() throws NoSuchMethodException {
        Scheduled scheduled = PublicationSchedule.class.getMethod("round").getAnnotation(Scheduled.class);

        assertThat(scheduled).as("the method runs on a schedule").isNotNull();
        assertThat(scheduled.cron()).isEqualTo("${yawar.analytics.publications.cron:*/15 * * * * *}");
    }
}
