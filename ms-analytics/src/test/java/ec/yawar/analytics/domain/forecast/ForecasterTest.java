package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.ArrayList;
import java.util.List;
import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/** Which method forecasts a series, against values computed apart ({@code src/test/reference/forecast_reference.py}). */
class ForecasterTest {

    private static final Offset<Double> EXACT = within(1e-9);
    private static final Offset<Double> CLOSE = within(1e-6);

    private final Forecaster forecaster = new Forecaster();

    private static double[] linear(int weeks) {
        double[] series = new double[weeks];
        for (int week = 0; week < weeks; week++) {
            series[week] = 3 * week + 5;
        }
        return series;
    }

    /** A level that grows half a unit a week plus a strong pattern that repeats every 52 weeks. */
    private static double[] strongSeason(int weeks) {
        double[] series = new double[weeks];
        for (int week = 0; week < weeks; week++) {
            series[week] = 200 + week / 2 + 5 * (((week % 52) * 7) % 13 - 6);
        }
        return series;
    }

    @Test
    void withFewerThanFourWeeksThereIsNoNumberAtAll() {
        for (double[] history : List.of(new double[0], new double[] {7}, new double[] {4, 0, 5})) {
            SeriesForecast forecast = forecaster.forecast(history);

            assertThat(forecast.status()).isEqualTo(ForecastStatus.INSUFFICIENT_DATA);
            assertThat(forecast.method()).isNull();
            assertThat(forecast.weeks()).isEmpty();
            assertThat(forecast.accuracy()).isNull();
            assertThat(forecast.baseline()).isNull();
            assertThat(forecast.weeksUsed()).isEqualTo(history.length);
            assertThat(forecast.shortHistory()).isTrue();
        }
    }

    @Test
    void withFourWeeksTheMovingAverageForecastsButNothingCanBeCheckedYet() {
        SeriesForecast forecast = forecaster.forecast(new double[] {4, 0, 5, 3});

        assertThat(forecast.status()).isEqualTo(ForecastStatus.OK);
        assertThat(forecast.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(forecast.shortHistory()).isTrue();
        assertThat(forecast.weeksUsed()).isEqualTo(4);
        assertThat(forecast.backtestWeeks()).isZero();
        assertThat(forecast.accuracy()).isNull();
        assertThat(forecast.weeks()).hasSize(4);
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(3.0, EXACT);
        assertThat(forecast.weeks().get(0).low()).isZero();
        assertThat(forecast.weeks().get(0).high()).isCloseTo(6.6995207067378075, EXACT);
        assertThat(forecast.weeks().get(3).high()).isCloseTo(10.399041413475615, EXACT);
    }

    @Test
    void withElevenWeeksItIsTheMovingAverageEvenWhenATrendIsPlainToSee() {
        SeriesForecast forecast = forecaster.forecast(linear(11));

        assertThat(forecast.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(forecast.shortHistory()).as("and the answer says so").isTrue();
        assertThat(forecast.backtestWeeks()).as("every week checked has four before it").isEqualTo(7);
        assertThat(forecast.accuracy().wape()).isCloseTo(0.4368131868131868, EXACT);
        assertThat(forecast.accuracy().mape()).isCloseTo(0.44033474262153255, EXACT);
        assertThat(forecast.baseline()).isNull();
        assertThat(forecast.weeks()).hasSize(4);
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(24.5, EXACT);
    }

    @Test
    void fromTwelveWeeksHoltReplacesTheBaselineWhenItDoesBetterOverTheSameWeeks() {
        SeriesForecast forecast = forecaster.forecast(linear(12));

        assertThat(forecast.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(forecast.shortHistory()).isFalse();
        assertThat(forecast.weeksUsed()).isEqualTo(12);
        assertThat(forecast.backtestWeeks()).isEqualTo(8);
        assertThat(forecast.accuracy().wape()).isCloseTo(0.0, EXACT);
        assertThat(forecast.baseline().wape()).as("the moving average over the same eight weeks")
                .isCloseTo(0.42272727272727273, EXACT);
        assertThat(forecast.baseline().mape()).isCloseTo(0.42970079453068305, EXACT);
        assertThat(forecast.baseline().weeks()).isEqualTo(forecast.accuracy().weeks()).isEqualTo(8);
        assertThat(forecast.weeks()).extracting(Interval::demand).hasSize(4);
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(41.0, CLOSE);
        assertThat(forecast.weeks().get(3).demand()).isCloseTo(50.0, CLOSE);
    }

    @Test
    void theBaselineStaysWhenNoOtherMethodBeatsIt() {
        double[] history = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41};

        SeriesForecast forecast = forecaster.forecast(history);

        assertThat(forecast.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(forecast.shortHistory()).isFalse();
        assertThat(forecast.accuracy().wape()).isCloseTo(0.579185520361991, EXACT);
        assertThat(forecast.accuracy().mape()).isCloseTo(0.3500164950223053, EXACT);
        assertThat(forecast.accuracy().mapeSkippedWeeks()).isEqualTo(2);
        assertThat(forecast.accuracy().intervalCoverage()).isCloseTo(0.625, EXACT);
        assertThat(forecast.baseline()).as("the method is the baseline itself").isNull();
        assertThat(forecast.weeks()).hasSize(4);
        assertThat(forecast.weeks().get(0)).isEqualTo(forecast.weeks().get(0));
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(27.625, EXACT);
        assertThat(forecast.weeks().get(0).low()).isCloseTo(12.410603381497843, EXACT);
        assertThat(forecast.weeks().get(2).high()).isCloseTo(53.97710794974985, EXACT);
        assertThat(forecast.weeks().get(3).low()).as("never negative").isZero();
    }

    @Test
    void holtWintersIsTriedOnlyWhenTwoWholeYearsAreLeftAfterTheBacktest() {
        // 111 weeks: 103 to train with once the eight of the backtest are set aside. One short.
        SeriesForecast oneShort = forecaster.forecast(strongSeason(111));
        assertThat(oneShort.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(oneShort.accuracy().wape()).isCloseTo(0.06822810590631365, EXACT);

        SeriesForecast enough = forecaster.forecast(strongSeason(112));
        assertThat(enough.method()).isEqualTo(ForecastMethod.HOLT_WINTERS);
        assertThat(enough.weeksUsed()).isEqualTo(112);
        assertThat(enough.accuracy().wape()).isCloseTo(0.02568746280385808, CLOSE);
        assertThat(enough.accuracy().mape()).isCloseTo(0.027158443426641855, CLOSE);
        assertThat(enough.accuracy().intervalCoverage()).isCloseTo(0.625, EXACT);
        assertThat(enough.baseline().wape()).isCloseTo(0.08073440643863179, EXACT);
        assertThat(enough.weeks()).hasSize(4);
        assertThat(enough.weeks().get(0).demand()).isCloseTo(246.82443453678536, CLOSE);
        assertThat(enough.weeks().get(1).demand()).isCloseTo(282.3717876095983, CLOSE);
        assertThat(enough.weeks().get(3).low()).isCloseTo(280.1171286913025, CLOSE);
        assertThat(enough.weeks().get(3).high()).isCloseTo(298.85194615126164, CLOSE);
    }

    @Test
    void aMethodThatNeedsMoreHistoryIsNotEvenFitted() {
        List<Integer> seasonalFits = new ArrayList<>();
        ForecastStrategy seasonal = new ForecastStrategy() {
            private final HoltWinters real = new HoltWinters();

            @Override
            public ForecastMethod method() {
                return real.method();
            }

            @Override
            public int minimumWeeks() {
                return real.minimumWeeks();
            }

            @Override
            public Fit fit(double[] history) {
                seasonalFits.add(history.length);
                return real.fit(history);
            }
        };
        Forecaster watched = new Forecaster(new MovingAverage(), List.of(new Holt(), seasonal));

        assertThat(watched.forecast(strongSeason(111)).status()).isEqualTo(ForecastStatus.OK);
        assertThat(seasonalFits).isEmpty();

        assertThat(watched.forecast(strongSeason(112)).method()).isEqualTo(ForecastMethod.HOLT_WINTERS);
        // The eight origins of the backtest and, once chosen, the whole history.
        assertThat(seasonalFits).containsExactly(104, 105, 106, 107, 108, 109, 110, 111, 112);
    }

    @Test
    void onATieTheSimplerMethodStays() {
        double[] flat = new double[20];
        java.util.Arrays.fill(flat, 9);

        SeriesForecast forecast = forecaster.forecast(flat);

        assertThat(forecast.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(forecast.accuracy().wape()).isZero();
        assertThat(forecast.accuracy().intervalCoverage()).isEqualTo(1.0);
        assertThat(forecast.weeks()).hasSize(4).containsOnly(new Interval(9, 9, 9));
    }

    @Test
    void aDemandThatFallsToNothingIsForecastAsNothingNeverAsLessThanNothing() {
        SeriesForecast forecast = forecaster.forecast(new double[] {9, 7, 6, 4, 3, 1, 1, 0, 0, 0, 0, 0, 0, 0});

        assertThat(forecast.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(forecast.accuracy().mapeSkippedWeeks()).isEqualTo(7);
        assertThat(forecast.weeks()).hasSize(4).allSatisfy(week -> {
            assertThat(week.demand()).isNotNegative();
            assertThat(week.low()).isNotNegative();
            assertThat(week.high()).isGreaterThanOrEqualTo(week.demand());
        });
        assertThat(forecast.weeks().get(1).demand()).isZero();
        assertThat(forecast.weeks().get(3).high()).isCloseTo(1.4582017883371303, CLOSE);
    }

    @Test
    void theHistoryIsLeftAsItWas() {
        double[] history = strongSeason(112);
        double[] before = history.clone();

        assertThat(forecaster.forecast(history).weeks()).hasSize(4);

        assertThat(history).containsExactly(before);
    }
}
