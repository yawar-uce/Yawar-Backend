package ec.yawar.analytics.application.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.ForecastStatus;
import ec.yawar.analytics.domain.forecast.Interval;
import ec.yawar.analytics.domain.forecast.SeriesForecast;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelSeries;
import ec.yawar.analytics.domain.model.TrainedModel;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

class CurrentDemandForecastTest {

    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");

    private final AtomicInteger reads = new AtomicInteger();
    private final InMemoryModels store = new InMemoryModels() {
        @Override
        public Optional<CurrentForecast> forecast(Dataset dataset) {
            reads.incrementAndGet();
            return super.forecast(dataset);
        }
    };
    private Duration ttl = Duration.ZERO;
    private final CurrentDemandForecast forecast = new CurrentDemandForecast(store, () -> ttl);

    private void aModelInForce(Dataset dataset) {
        ModelSeries fitted = new ModelSeries("O_POS", "RBC", LAST_WEEK, new SeriesForecast(ForecastStatus.OK,
                ForecastMethod.HOLT, Map.of("alpha", 0.3, "beta", 0.1), false, 20, 8,
                List.of(new Interval(10, 5, 15), new Interval(20, 15, 25), new Interval(30, 25, 35),
                        new Interval(40, 35, 45)), null, null), List.of(9.0));
        ModelSeries unknown = new ModelSeries("AB_NEG", "PLATELETS", LAST_WEEK, SeriesForecast.insufficient(2),
                List.of(0.0, 1.0));
        store.saveForecast(new CurrentForecast(dataset, 1, NOW, NOW,
                new TrainedModel(LAST_WEEK.minusWeeks(19), LAST_WEEK, 20, 8, null, List.of(fitted, unknown))));
    }

    @Test
    void theWeeklyDemandIsTheMeanOfTheForecastWeeksOfTheCurrentModel() {
        aModelInForce(Dataset.DEMO);

        assertThat(forecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).hasValue(25.0);
    }

    @Test
    void withoutAModelOrForASeriesItCannotForecastThereIsNoNumber() {
        assertThat(forecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).as("no model yet").isEmpty();

        aModelInForce(Dataset.DEMO);

        assertThat(forecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).as("now there is one").isPresent();
        assertThat(forecast.weeklyDemand(Dataset.DEMO, "AB_NEG", "PLATELETS")).as("too little history").isEmpty();
        assertThat(forecast.weeklyDemand(Dataset.DEMO, "A_POS", "PLASMA")).as("the model does not have it").isEmpty();
        assertThat(forecast.weeklyDemand(Dataset.REAL, "O_POS", "RBC")).as("another dataset").isEmpty();
    }

    @Test
    void theForecastIsReadOnceForEverySeriesWhileTheIndicatorsAreRemembered() {
        aModelInForce(Dataset.DEMO);
        ttl = Duration.ofSeconds(5);

        for (int question = 0; question < 32; question++) {
            assertThat(forecast.weeklyDemand(Dataset.DEMO, "O_POS", "RBC")).hasValue(25.0);
        }

        assertThat(reads.get()).isEqualTo(1);
    }
}
