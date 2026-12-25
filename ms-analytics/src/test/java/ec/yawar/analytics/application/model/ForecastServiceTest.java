package ec.yawar.analytics.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ForecastList;
import ec.yawar.analytics.domain.model.ModelPage;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainedModel;
import ec.yawar.analytics.domain.model.Training;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Now is Saturday 4 March 2090, 10:00 in Guayaquil: the week in progress is that of Monday 27 February. */
class ForecastServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final DataSpan SPAN = new DataSpan(Instant.parse("2089-10-10T05:00:00Z"),
            Instant.parse("2090-03-04T14:59:58Z"));

    private final InMemoryModels store = new InMemoryModels();
    private final IndicatorsReader reader = mock(IndicatorsReader.class);
    private final ForecastService service = new ForecastService(store, reader, Clock.fixed(NOW, ZoneOffset.UTC));

    /** Twenty weeks in which O positive red cells grow three units a week. */
    private static TrainedModel model() {
        List<WeeklyDemand> rows = new ArrayList<>();
        for (int week = 0; week < 20; week++) {
            rows.add(new WeeklyDemand(LAST_WEEK.minusWeeks(19L - week), "O_POS", "RBC", 3L * week + 5));
        }
        return Training.train(DemandSeries.of(rows, LAST_WEEK), LAST_WEEK);
    }

    private void versions(Dataset dataset, int howMany) {
        for (int number = 1; number <= howMany; number++) {
            store.save(new ModelVersion(dataset, number, number == howMany ? ModelStatus.CURRENT : ModelStatus.REPLACED,
                    NOW.minusSeconds(100L - number), UUID.randomUUID(), model()));
        }
    }

    @Test
    void beforeTheFirstTrainingTheForecastsSayThereAreNotEnoughData() {
        when(reader.span(Dataset.REAL)).thenReturn(SPAN);

        ForecastList list = service.forecasts(Dataset.REAL, null, null);

        assertThat(list.items()).hasSize(32);
        assertThat(list.items()).extracting(ForecastList.Item::status).containsOnly(ForecastStatus.INSUFFICIENT_DATA);
        assertThat(list.modelVersion()).isNull();
        assertThat(list.period()).isEqualTo(new Period(LocalDate.parse("2090-02-27"), LocalDate.parse("2090-03-26")));
        assertThat(list.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(list.dataSince()).isEqualTo(SPAN.dataSince());
    }

    @Test
    void theForecastsAreThoseInForceOfTheDatasetAskedFor() {
        when(reader.span(Dataset.DEMO)).thenReturn(SPAN);
        when(reader.span(Dataset.REAL)).thenReturn(DataSpan.nothing());
        store.saveForecast(new CurrentForecast(Dataset.DEMO, 4, NOW.minusSeconds(90), NOW.minusSeconds(30), model()));

        ForecastList demo = service.forecasts(Dataset.DEMO, "O_POS", "RBC");
        ForecastList real = service.forecasts(Dataset.REAL, "O_POS", "RBC");

        assertThat(demo.items()).hasSize(1);
        assertThat(demo.modelVersion()).isEqualTo(4);
        assertThat(demo.trainedAt()).isEqualTo(NOW.minusSeconds(90));
        assertThat(demo.items().getFirst().status()).isEqualTo(ForecastStatus.OK);
        assertThat(demo.items().getFirst().weeks()).hasSize(4);
        assertThat(demo.items().getFirst().weeks().getFirst().weekStart()).isEqualTo(LocalDate.parse("2090-02-27"));
        assertThat(demo.items().getFirst().weeks().getFirst().demand()).as("3 × 20 + 5, the next of the line")
                .isBetween(64.0, 66.0);
        assertThat(real.items()).hasSize(1);
        assertThat(real.modelVersion()).isNull();
        assertThat(real.dataSince()).isNull();
    }

    @Test
    void theVersionsComeInPagesTheNewestFirst() {
        when(reader.span(Dataset.DEMO)).thenReturn(SPAN);
        versions(Dataset.DEMO, 5);
        versions(Dataset.REAL, 1);

        ModelPage second = service.models(Dataset.DEMO, 1, 2);
        ModelPage last = service.models(Dataset.DEMO, 2, 2);
        ModelPage beyond = service.models(Dataset.DEMO, 3, 2);

        assertThat(second.items()).extracting(ModelPage.Version::version).containsExactly(3, 2);
        assertThat(second.page()).isEqualTo(1);
        assertThat(second.size()).isEqualTo(2);
        assertThat(second.totalItems()).isEqualTo(5);
        assertThat(second.totalPages()).isEqualTo(3);
        assertThat(second.period()).isEqualTo(new Period(LAST_WEEK.minusWeeks(19), LocalDate.parse("2090-02-26")));
        assertThat(second.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(last.items()).extracting(ModelPage.Version::version).containsExactly(1);
        assertThat(beyond.items()).isEmpty();
        assertThat(beyond.totalItems()).isEqualTo(5);
    }

    @Test
    void beforeTheFirstTrainingThereAreNoVersions() {
        when(reader.span(Dataset.REAL)).thenReturn(DataSpan.nothing());
        versions(Dataset.DEMO, 2);

        ModelPage page = service.models(Dataset.REAL, 0, 20);

        assertThat(page.dataset()).isEqualTo(Dataset.REAL);
        assertThat(page.items()).isEmpty();
        assertThat(page.period()).isNull();
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalItems()).isZero();
    }

    @Test
    void whenTheDatabaseDoesNotAnswerNothingIsMadeUp() {
        when(reader.span(Dataset.REAL)).thenReturn(SPAN);
        store.failure = new AnalyticsUnavailableException("down", null);

        assertThatThrownBy(() -> service.forecasts(Dataset.REAL, null, null))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThatThrownBy(() -> service.models(Dataset.REAL, 0, 20))
                .isInstanceOf(AnalyticsUnavailableException.class);
    }
}
