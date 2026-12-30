package ec.yawar.analytics.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.Accuracy;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.ModelPage.Series;
import ec.yawar.analytics.domain.model.ModelPage.Version;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ModelPageTest {

    private static final LocalDate FIRST_WEEK = LocalDate.parse("2087-03-03");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final Instant TRAINED = Instant.parse("2090-02-27T11:00:12Z");
    private static final UUID RUN = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");
    private static final DataSpan SPAN = new DataSpan(Instant.parse("2087-03-03T05:00:00Z"),
            Instant.parse("2090-03-04T14:59:58Z"));

    private static ModelVersion version(int number, ModelStatus status) {
        ModelSeries fitted = new ModelSeries("O_POS", "RBC", LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.HOLT, Map.of("beta", 0.1, "alpha", 0.3), false, 148, 8,
                List.of(new Interval(41, 33, 49)), new Accuracy(8, 0.14444, 1, 0.13336, 0.75, 10, 80), null),
                List.of(38.0));
        ModelSeries untested = new ModelSeries("O_POS", "PLASMA", LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.MOVING_AVERAGE, Map.of("window", 8.0), true, 4, 0, List.of(new Interval(2, 0, 4)),
                null, null), List.of(2.0));
        ModelSeries unknown = new ModelSeries("AB_NEG", "PLATELETS", LAST_WEEK, SeriesForecast.insufficient(2),
                List.of(0.0, 1.0));
        return new ModelVersion(Dataset.DEMO, number, status, TRAINED.plusSeconds(number), RUN,
                new TrainedModel(FIRST_WEEK, LAST_WEEK, 148, 8, new Accuracy(256, 0.40414, 74, 0.15949, 0.78125, 9, 60),
                        List.of(fitted, untested, unknown)));
    }

    @Test
    void aVersionShowsItsErrorsAndEachSeriesWithHistory() {
        ModelPage page = ModelPage.of(Dataset.DEMO, SPAN, version(3, ModelStatus.CURRENT),
                List.of(version(3, ModelStatus.CURRENT)), 0, 20, 1);

        assertThat(page.items()).hasSize(1);
        assertThat(page.items().getFirst()).isEqualTo(new Version(3, ModelStatus.CURRENT, TRAINED.plusSeconds(3), RUN,
                148, 8, 0.1595, 0.4041, 74, 0.7813,
                List.of(new Series("O_POS", "RBC", ForecastMethod.HOLT, Map.of("alpha", 0.3, "beta", 0.1), 148, 0.1334,
                                0.1444, 1, 0.75),
                        new Series("O_POS", "PLASMA", ForecastMethod.MOVING_AVERAGE, Map.of("window", 8.0), 4, null,
                                null, 0, null))));
        assertThat(page.items().getFirst().series().getFirst().parameters().keySet()).as("always in the same order")
                .containsExactly("alpha", "beta");
    }

    @Test
    void thePeriodIsTheWeeksTheCurrentVersionWasTrainedWith() {
        ModelPage page = ModelPage.of(Dataset.DEMO, SPAN, version(2, ModelStatus.CURRENT),
                List.of(version(3, ModelStatus.REJECTED), version(2, ModelStatus.CURRENT)), 0, 2, 3);

        assertThat(page.dataset()).isEqualTo(Dataset.DEMO);
        assertThat(page.period()).as("from its first Monday to the Sunday of its last week")
                .isEqualTo(new Period(FIRST_WEEK, LocalDate.parse("2090-02-26")));
        assertThat(page.updatedAt()).isEqualTo(SPAN.updatedAt());
        assertThat(page.dataSince()).isEqualTo(SPAN.dataSince());
        assertThat(page.items()).extracting(Version::version).containsExactly(3, 2);
        assertThat(page.items()).extracting(Version::status).containsExactly(ModelStatus.REJECTED, ModelStatus.CURRENT);
        assertThat(page.page()).isZero();
        assertThat(page.size()).isEqualTo(2);
        assertThat(page.totalItems()).isEqualTo(3);
        assertThat(page.totalPages()).isEqualTo(2);
    }

    @Test
    void beforeTheFirstTrainingThereIsNoPeriodAndNoPage() {
        ModelPage page = ModelPage.of(Dataset.REAL, DataSpan.nothing(), null, List.of(), 0, 20, 0);

        assertThat(page.dataset()).isEqualTo(Dataset.REAL);
        assertThat(page.period()).isNull();
        assertThat(page.items()).isEmpty();
        assertThat(page.size()).isEqualTo(20);
        assertThat(page.totalItems()).isZero();
        assertThat(page.totalPages()).isZero();
    }

    @Test
    void thePagesAreThoseNeededForEveryVersion() {
        ModelVersion current = version(41, ModelStatus.CURRENT);

        assertThat(ModelPage.of(Dataset.DEMO, SPAN, current, List.of(), 2, 20, 41).totalPages()).isEqualTo(3);
        assertThat(ModelPage.of(Dataset.DEMO, SPAN, current, List.of(), 2, 20, 40).totalPages()).isEqualTo(2);
        assertThat(ModelPage.of(Dataset.DEMO, SPAN, current, List.of(), 2, 20, 41).page()).isEqualTo(2);
        assertThat(ModelPage.of(Dataset.DEMO, SPAN, current, List.of(), 0, 1, 41).totalPages()).isEqualTo(41);
    }
}
