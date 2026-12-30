package ec.yawar.analytics.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.archive.ArchiveException;
import ec.yawar.analytics.application.archive.ArchiveService;
import ec.yawar.analytics.application.archive.ArchivedMonth;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import java.lang.reflect.Method;
import java.time.YearMonth;
import java.time.ZonedDateTime;
import java.util.Optional;
import org.junit.jupiter.api.Test;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

class MonthlyArchiveTest {

    private final ArchiveService service = mock(ArchiveService.class);
    private final MonthlyArchive monthly = new MonthlyArchive(service);

    @Test
    void itArchivesTheMonthThatEndedIfItIsNotYet() {
        when(service.archiveLastMonthOnce()).thenReturn(
                Optional.of(new ArchivedMonth(YearMonth.of(2090, 2), "events-2090-02.parquet", 3)));

        monthly.archive();

        verify(service).archiveLastMonthOnce();
    }

    @Test
    void whenTheHistoryOrTheStoreFailNothingIsThrownAndTheNextDayTriesAgain() {
        when(service.archiveLastMonthOnce())
                .thenThrow(new AnalyticsUnavailableException("down", null))
                .thenThrow(new ArchiveException(ArchiveException.Reason.STORE_FAILED, "no folder", null))
                .thenReturn(Optional.empty());

        assertThatCode(() -> {
            monthly.archive();
            monthly.archive();
            monthly.archive();
        }).doesNotThrowAnyException();

        verify(service, org.mockito.Mockito.times(3)).archiveLastMonthOnce();
    }

    @Test
    void itTriesEveryDayAtHalfPastSixInTheNetworkUnlessConfigured() throws NoSuchMethodException {
        Method archive = MonthlyArchive.class.getMethod("archive");
        Scheduled scheduled = archive.getAnnotation(Scheduled.class);

        assertThat(scheduled).as("the method runs on a schedule").isNotNull();
        assertThat(scheduled.cron()).isEqualTo("${yawar.analytics.archive.cron:0 30 6 * * *}");
        assertThat(scheduled.zone()).isEqualTo("America/Guayaquil");
        ZonedDateTime saturday = ZonedDateTime.parse("2090-03-04T10:00:00-05:00[America/Guayaquil]");
        assertThat(CronExpression.parse("0 30 6 * * *").next(saturday))
                .isEqualTo(ZonedDateTime.parse("2090-03-05T06:30:00-05:00[America/Guayaquil]"));
    }
}
