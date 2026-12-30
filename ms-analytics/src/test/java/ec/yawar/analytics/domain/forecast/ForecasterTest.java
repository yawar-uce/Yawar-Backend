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

    /** Twenty weeks, two of them without demand among the last eight. */
    private static final double[] B1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29, 0, 31, 35, 0, 36, 40, 38, 41};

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
    void untilThereAreEightWeeksToChooseWithBesidesTheOnesThatMeasureItIsTheMovingAverage() {
        for (int weeks = 12; weeks < 20; weeks++) {
            SeriesForecast forecast = forecaster.forecast(linear(weeks));

            assertThat(forecast.method()).as(weeks + " weeks").isEqualTo(ForecastMethod.MOVING_AVERAGE);
            assertThat(forecast.shortHistory()).isFalse();
            assertThat(forecast.backtestWeeks()).isEqualTo(8);
        }
        assertThat(forecaster.forecast(linear(19)).accuracy().wape()).isCloseTo(0.27835051546391754, EXACT);
    }

    @Test
    void fromTwentyWeeksHoltReplacesTheBaselineWhenItDidBetterInTheWeeksBefore() {
        SeriesForecast forecast = forecaster.forecast(linear(20));

        assertThat(forecast.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(forecast.shortHistory()).isFalse();
        assertThat(forecast.weeksUsed()).isEqualTo(20);
        assertThat(forecast.backtestWeeks()).isEqualTo(8);
        assertThat(forecast.accuracy().wape()).isCloseTo(0.0, EXACT);
        assertThat(forecast.baseline().wape()).as("the moving average over the same eight weeks")
                .isCloseTo(0.2621359223300971, EXACT);
        assertThat(forecast.baseline().mape()).isCloseTo(0.26695805269546363, EXACT);
        assertThat(forecast.baseline().weeks()).isEqualTo(forecast.accuracy().weeks()).isEqualTo(8);
        assertThat(forecast.weeks()).extracting(Interval::demand).hasSize(4);
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(65.0, CLOSE);
        assertThat(forecast.weeks().get(3).demand()).isCloseTo(74.0, CLOSE);
    }

    @Test
    void theErrorIsMeasuredInWeeksThatDidNotChooseTheMethodEvenWhenTheBaselineDoesBetterThere() {
        SeriesForecast forecast = forecaster.forecast(B1);

        // Weeks 5 to 12 grow and Holt follows them; the last eight have two weeks of nothing and Holt does worse.
        assertThat(forecast.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(forecast.accuracy().wape()).isCloseTo(0.7257295152294215, EXACT);
        assertThat(forecast.accuracy().mape()).isCloseTo(0.48239462697678537, EXACT);
        assertThat(forecast.accuracy().mapeSkippedWeeks()).isEqualTo(2);
        assertThat(forecast.accuracy().intervalCoverage()).isCloseTo(0.25, EXACT);
        assertThat(forecast.baseline().wape()).as("and the answer shows it").isCloseTo(0.579185520361991, EXACT);
    }

    @Test
    void whateverHappensInTheWeeksThatMeasureTheMethodIsTheSame() {
        for (double[] history : List.of(linear(40), B1, strongSeason(120))) {
            ForecastMethod method = forecaster.forecast(history).method();
            for (double demand : new double[] {0, 1, 500}) {
                double[] another = history.clone();
                java.util.Arrays.fill(another, history.length - 8, history.length, demand);

                assertThat(forecaster.forecast(another).method()).as(history.length + " weeks, then " + demand)
                        .isEqualTo(method);
            }
        }
    }

    @Test
    void theBaselineStaysWhenNoOtherMethodBeatsItInTheWeeksBefore() {
        double[] history = java.util.Arrays.copyOf(B1, 28);
        System.arraycopy(new double[] {39, 44, 42, 45, 43, 47, 46, 48}, 0, history, 20, 8);

        SeriesForecast forecast = forecaster.forecast(history);

        assertThat(forecast.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(forecast.shortHistory()).isFalse();
        assertThat(forecast.accuracy().wape()).isCloseTo(0.1606638418079096, EXACT);
        assertThat(forecast.accuracy().mape()).isCloseTo(0.16377060931006981, EXACT);
        assertThat(forecast.accuracy().mapeSkippedWeeks()).isZero();
        assertThat(forecast.accuracy().intervalCoverage()).isCloseTo(1.0, EXACT);
        assertThat(forecast.baseline()).as("the method is the baseline itself").isNull();
        assertThat(forecast.weeks()).hasSize(4);
        assertThat(forecast.weeks().get(0).demand()).isCloseTo(44.25, EXACT);
        assertThat(forecast.weeks().get(0).low()).isCloseTo(30.359501386943315, EXACT);
        assertThat(forecast.weeks().get(2).high()).isCloseTo(68.3090493402792, EXACT);
    }

    @Test
    void holtWintersIsTriedOnlyWhenTwoWholeYearsAreLeftBeforeTheWeeksThatChoose() {
        // 119 weeks: 103 to train with once eight to choose and eight to measure are set aside. One short.
        SeriesForecast oneShort = forecaster.forecast(strongSeason(119));
        assertThat(oneShort.method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(oneShort.accuracy().wape()).isCloseTo(0.06557867049258728, EXACT);

        SeriesForecast enough = forecaster.forecast(strongSeason(120));
        assertThat(enough.method()).isEqualTo(ForecastMethod.HOLT_WINTERS);
        assertThat(enough.weeksUsed()).isEqualTo(120);
        assertThat(enough.accuracy().wape()).isCloseTo(0.003963193526968794, CLOSE);
        assertThat(enough.accuracy().mape()).isCloseTo(0.003987175600739651, CLOSE);
        assertThat(enough.accuracy().intervalCoverage()).isCloseTo(1.0, EXACT);
        assertThat(enough.baseline().wape()).isCloseTo(0.06585365853658537, EXACT);
        assertThat(enough.weeks()).hasSize(4);
        assertThat(enough.weeks().get(0).demand()).isCloseTo(271.0507532697983, CLOSE);
        assertThat(enough.weeks().get(1).demand()).isCloseTo(241.57175575474454, CLOSE);
        assertThat(enough.weeks().get(3).low()).isCloseTo(239.5388422193747, CLOSE);
        assertThat(enough.weeks().get(3).high()).isCloseTo(257.68855568940137, CLOSE);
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

        assertThat(watched.forecast(strongSeason(119)).status()).isEqualTo(ForecastStatus.OK);
        assertThat(seasonalFits).isEmpty();

        assertThat(watched.forecast(strongSeason(120)).method()).isEqualTo(ForecastMethod.HOLT_WINTERS);
        // The eight weeks that choose, the eight that measure and, once chosen, the whole history.
        assertThat(seasonalFits).containsExactly(104, 105, 106, 107, 108, 109, 110, 111, 112, 113, 114, 115, 116, 117,
                118, 119, 120);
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
        SeriesForecast forecast = forecaster.forecast(new double[] {30, 29, 27, 26, 25, 23, 22, 20, 19, 17,
                16, 14, 13, 11, 10, 8, 7, 5, 3, 0});

        assertThat(forecast.method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(forecast.accuracy().mapeSkippedWeeks()).isEqualTo(1);
        assertThat(forecast.weeks()).hasSize(4).allSatisfy(week -> {
            assertThat(week.demand()).isNotNegative();
            assertThat(week.low()).isNotNegative();
            assertThat(week.high()).isGreaterThanOrEqualTo(week.demand());
        });
        assertThat(forecast.weeks().get(1).demand()).isZero();
        assertThat(forecast.weeks().get(3).high()).isZero();
    }

    @Test
    void theHistoryIsLeftAsItWas() {
        double[] history = strongSeason(120);
        double[] before = history.clone();

        assertThat(forecaster.forecast(history).weeks()).hasSize(4);

        assertThat(history).containsExactly(before);
    }
}
