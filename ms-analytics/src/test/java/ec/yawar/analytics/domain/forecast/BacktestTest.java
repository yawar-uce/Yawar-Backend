package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** The backtest against values computed apart ({@code src/test/reference/forecast_reference.py}). */
class BacktestTest {

    private static final Offset<Double> EXACT = within(1e-9);

    /** Twenty weeks, two of them without demand among the last eight. */
    private static final double[] B1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41};

    @Test
    void theMovingAverageOverTheLastEightWeeksOneWeekAheadEachTime() {
        Backtest.Result result = Backtest.run(new MovingAverage(), B1, 8);

        assertThat(result.weeks()).extracting(Backtest.Week::index).containsExactly(12, 13, 14, 15, 16, 17, 18, 19);
        assertThat(result.weeks()).extracting(Backtest.Week::actual)
                .containsExactly(0.0, 31.0, 35.0, 0.0, 36.0, 40.0, 38.0, 41.0);
        assertThat(result.weeks()).extracting(week -> week.forecast().demand())
                .containsExactly(24.75, 22.25, 23.75, 25.25, 22.125, 23.625, 25.125, 26.125);
        assertThat(result.weeks().getFirst().forecast().low()).isCloseTo(17.248009088624737, EXACT);
        assertThat(result.weeks().getLast().forecast().high()).isCloseTo(41.09659982430545, EXACT);
    }

    @Test
    void theMapeLeavesOutTheWeeksOfZeroDemandAndSaysHowMany() {
        Accuracy accuracy = Backtest.run(new MovingAverage(), B1, 8).accuracy();

        assertThat(accuracy.weeks()).isEqualTo(8);
        assertThat(accuracy.mape()).isCloseTo(0.3500164950223053, EXACT);
        assertThat(accuracy.mapeSkippedWeeks()).isEqualTo(2);
    }

    @Test
    void theWapeCountsEveryWeekAndTheCoverageIsMeasured() {
        Accuracy accuracy = Backtest.run(new MovingAverage(), B1, 8).accuracy();

        assertThat(accuracy.wape()).isCloseTo(0.579185520361991, EXACT);
        assertThat(accuracy.intervalCoverage()).isCloseTo(0.625, EXACT);
        assertThat(accuracy.demand()).isCloseTo(221.0, EXACT);
        assertThat(accuracy.absoluteError()).isCloseTo(0.579185520361991 * 221, EXACT);
    }

    @Test
    void holtOverTheSameWeeks() {
        Backtest.Result result = Backtest.run(new Holt(), B1, 8);

        assertThat(result.weeks()).hasSize(8);
        assertThat(result.weeks().get(0).forecast().demand()).isCloseTo(31.964654586838996, EXACT);
        assertThat(result.weeks().get(1).forecast()).as("a forecast below zero is zero").isEqualTo(new Interval(0, 0, 0));
        assertThat(result.accuracy().mape()).isCloseTo(0.48239462697678537, EXACT);
        assertThat(result.accuracy().mapeSkippedWeeks()).isEqualTo(2);
        assertThat(result.accuracy().wape()).isCloseTo(0.7257295152294215, EXACT);
        assertThat(result.accuracy().intervalCoverage()).isCloseTo(0.25, EXACT);
    }

    @Test
    void whenNothingWasAskedForInAnyWeekThereIsNoPercentageButTheCoverageIsStillMeasured() {
        double[] history = {5, 6, 4, 7, 5, 6, 0, 0, 0, 0, 0, 0, 0, 0};

        Accuracy accuracy = Backtest.run(new MovingAverage(), history, 8).accuracy();

        assertThat(accuracy.mape()).isNull();
        assertThat(accuracy.mapeSkippedWeeks()).isEqualTo(8);
        assertThat(accuracy.wape()).isNull();
        assertThat(accuracy.intervalCoverage()).isCloseTo(0.625, EXACT);
        assertThat(accuracy.absoluteError()).isPositive();
    }

    @Test
    void noWeekIsForecastWithItsOwnValueOrAnyLaterOne() {
        Backtest.Result original = Backtest.run(new Holt(), B1, 8);
        assertThat(original.weeks()).hasSize(8);

        for (int origin = 12; origin < B1.length; origin++) {
            // The same past, another future: everything from the week to forecast on is changed.
            double[] altered = B1.clone();
            for (int week = origin; week < altered.length; week++) {
                altered[week] = altered[week] * 3 + 100;
            }
            Backtest.Week week = Backtest.run(new Holt(), altered, 8).weeks().get(origin - 12);

            assertThat(week.forecast()).as("forecast of week " + origin)
                    .isEqualTo(original.weeks().get(origin - 12).forecast());
            assertThat(week.actual()).isEqualTo(altered[origin]);
        }
        // And the past does matter: the check above is not blind.
        double[] anotherPast = B1.clone();
        anotherPast[11] = 90;
        assertThat(Backtest.run(new Holt(), anotherPast, 8).weeks().getFirst().forecast())
                .isNotEqualTo(original.weeks().getFirst().forecast());
    }

    @Test
    void theMethodIsOnlyEverGivenTheWeeksBeforeTheOneItForecasts() {
        List<double[]> given = new ArrayList<>();
        ForecastStrategy spy = new ForecastStrategy() {
            @Override
            public ForecastMethod method() {
                return ForecastMethod.MOVING_AVERAGE;
            }

            @Override
            public int minimumWeeks() {
                return 1;
            }

            @Override
            public Fit fit(double[] history) {
                given.add(history);
                return new MovingAverage().fit(history);
            }
        };
        double[] history = B1.clone();

        Backtest.run(spy, history, 8);

        assertThat(given).extracting(part -> part.length).containsExactly(12, 13, 14, 15, 16, 17, 18, 19);
        assertThat(given).allSatisfy(part -> assertThat(part).isNotSameAs(history));
        assertThat(given.getFirst()).containsExactly(12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29);
    }

    @Test
    void thereMustBeEnoughHistoryBeforeTheWeeksOfTheBacktest() {
        assertThatThrownBy(() -> Backtest.run(new Holt(), new double[] {1, 2, 3, 4, 5, 6, 7, 8, 9}, 8))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> Backtest.run(new MovingAverage(), B1, 0))
                .isInstanceOf(IllegalArgumentException.class);
    }
}
