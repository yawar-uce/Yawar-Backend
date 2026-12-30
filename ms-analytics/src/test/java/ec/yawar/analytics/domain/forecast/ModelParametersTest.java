package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.List;
import java.util.Map;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** What a model version keeps of a method, and a forecast with the method already decided. */
class ModelParametersTest {

    private static final Offset<Double> EXACT = within(1e-9);
    private static final double[] S1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29};
    private static final double[] B1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41};

    /** B1 and eight weeks more: the moving average did best in the weeks that choose. */
    private static final double[] STEADY = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38,
            41, 39, 44, 42, 45, 43, 47, 46, 48};

    private final Forecaster forecaster = new Forecaster();

    private static double[] strongSeason(int weeks) {
        double[] series = new double[weeks];
        for (int week = 0; week < weeks; week++) {
            series[week] = 200 + week / 2 + 5 * (((week % 52) * 7) % 13 - 6);
        }
        return series;
    }

    @Test
    void everyMethodSaysTheParametersItEndedWith() {
        assertThat(new MovingAverage().fit(S1).parameters()).isEqualTo(Map.of("window", 8.0));
        assertThat(new Holt().fit(S1).parameters()).isEqualTo(Map.of("alpha", 0.3, "beta", 0.9));
        assertThat(new HoltWinters().fit(strongSeason(112)).parameters())
                .containsOnlyKeys("alpha", "beta", "gamma", "seasonLength").containsEntry("seasonLength", 52.0);
    }

    @Test
    void theForecastOfASeriesCarriesThem() {
        assertThat(forecaster.forecast(STEADY).parameters()).isEqualTo(Map.of("window", 8.0));
        assertThat(forecaster.forecast(strongSeason(120)).parameters()).containsEntry("seasonLength", 52.0);
        assertThat(forecaster.forecast(new double[] {1, 2}).parameters()).isEmpty();
    }

    @Test
    void thereIsAStrategyForEveryMethod() {
        for (ForecastMethod method : ForecastMethod.values()) {
            assertThat(Forecaster.strategy(method).method()).isEqualTo(method);
        }
    }

    @Test
    void withTheMethodDecidedItIsThatMethodEvenWhenAnotherWouldDoBetter() {
        // Over the last eight weeks the moving average does better (WAPE 0.579 against 0.726 of Holt).
        SeriesForecast holt = forecaster.forecast(B1, ForecastMethod.HOLT);

        assertThat(holt.status()).isEqualTo(ForecastStatus.OK);
        assertThat(holt.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(holt.parameters()).containsOnlyKeys("alpha", "beta");
        assertThat(holt.accuracy().wape()).isCloseTo(0.7257295152294215, EXACT);
        assertThat(holt.baseline().wape()).isCloseTo(0.579185520361991, EXACT);
        assertThat(holt.weeks()).hasSize(4);
        assertThat(holt.weeksUsed()).isEqualTo(20);
        assertThat(holt.backtestWeeks()).isEqualTo(8);
    }

    @Test
    void withTheBaselineDecidedItIsTheSameAnswerAsWhenTheBaselineWins() {
        assertThat(forecaster.forecast(STEADY, ForecastMethod.MOVING_AVERAGE)).isEqualTo(forecaster.forecast(STEADY));
        assertThat(forecaster.forecast(STEADY).method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
    }

    @Test
    void withoutMethodOrWithoutTheHistoryItNeedsThereIsNoNumber() {
        for (SeriesForecast none : List.of(
                forecaster.forecast(B1, null),
                forecaster.forecast(new double[] {4, 0, 5}, ForecastMethod.MOVING_AVERAGE),
                forecaster.forecast(strongSeason(111), ForecastMethod.HOLT_WINTERS))) {
            assertThat(none.status()).isEqualTo(ForecastStatus.INSUFFICIENT_DATA);
            assertThat(none.method()).isNull();
            assertThat(none.weeks()).isEmpty();
        }
        assertThat(forecaster.forecast(strongSeason(112), ForecastMethod.HOLT_WINTERS).method())
                .isEqualTo(ForecastMethod.HOLT_WINTERS);
    }

    @Test
    void theErrorsOfSeveralSeriesTogetherAreThoseOfAllTheirWeeks() {
        double[] zeros = {5, 6, 4, 7, 5, 6, 0, 0, 0, 0, 0, 0, 0, 0};
        Backtest.Result one = Backtest.run(new MovingAverage(), B1, 8);
        Backtest.Result other = Backtest.run(new MovingAverage(), zeros, 8);
        List<Backtest.Week> all = new java.util.ArrayList<>(one.weeks());
        all.addAll(other.weeks());
        Accuracy expected = Accuracy.of(all);

        Accuracy together = Accuracy.together(List.of(one.accuracy(), other.accuracy()));

        assertThat(together.weeks()).isEqualTo(16);
        assertThat(together.mapeSkippedWeeks()).isEqualTo(10);
        assertThat(together.mape()).isCloseTo(expected.mape(), EXACT);
        assertThat(together.wape()).isCloseTo(expected.wape(), EXACT);
        assertThat(together.intervalCoverage()).isCloseTo(expected.intervalCoverage(), EXACT);
        assertThat(together.absoluteError()).isCloseTo(expected.absoluteError(), EXACT);
        assertThat(Accuracy.together(List.of(other.accuracy())).mape()).as("no week with demand").isNull();
        assertThat(Accuracy.together(List.of(other.accuracy())).wape()).isNull();
    }
}
