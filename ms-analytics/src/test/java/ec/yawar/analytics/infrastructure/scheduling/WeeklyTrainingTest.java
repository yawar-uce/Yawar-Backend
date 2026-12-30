package ec.yawar.analytics.infrastructure.scheduling;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.TrainingRequests;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.infrastructure.config.TrainingProperties;
import java.lang.reflect.Method;
import java.time.Duration;
import java.time.ZonedDateTime;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.InOrder;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.scheduling.support.CronExpression;

class WeeklyTrainingTest {

    private final TrainingRequests requests = mock(TrainingRequests.class);

    private WeeklyTraining weekly(Dataset... datasets) {
        return new WeeklyTraining(requests, new TrainingProperties("0 0 6 * * *", List.of(datasets),
                Duration.ofSeconds(5)));
    }

    @Test
    void itAsksForTheTrainingOfTheWeekOfEveryConfiguredDataset() {
        weekly(Dataset.REAL, Dataset.DEMO).ask();

        InOrder order = inOrder(requests);
        order.verify(requests).weekly(Dataset.REAL);
        order.verify(requests).weekly(Dataset.DEMO);
    }

    @Test
    void whenOneCannotBeAskedForTheOthersStillAreAndNothingIsThrown() {
        when(requests.weekly(Dataset.REAL)).thenThrow(new AnalyticsUnavailableException("down", null));

        assertThatCode(() -> weekly(Dataset.REAL, Dataset.DEMO).ask()).doesNotThrowAnyException();

        verify(requests).weekly(Dataset.DEMO);
    }

    @Test
    void itIsAskedForEveryDayAtSixInTheNetworkUnlessConfigured() throws NoSuchMethodException {
        Method ask = WeeklyTraining.class.getMethod("ask");
        Scheduled scheduled = ask.getAnnotation(Scheduled.class);

        assertThat(scheduled).as("the method runs on a schedule").isNotNull();
        assertThat(scheduled.cron()).isEqualTo("${yawar.analytics.training.cron:0 0 6 * * *}");
        assertThat(scheduled.zone()).isEqualTo("America/Guayaquil");
        ZonedDateTime saturday = ZonedDateTime.parse("2090-03-04T10:00:00-05:00[America/Guayaquil]");
        assertThat(CronExpression.parse("0 0 6 * * *").next(saturday))
                .isEqualTo(ZonedDateTime.parse("2090-03-05T06:00:00-05:00[America/Guayaquil]"));
    }
}
