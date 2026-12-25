package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;

import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

/**
 * The three methods against values computed apart, in plain Python without any library
 * ({@code src/test/reference/forecast_reference.py} prints every number expected here).
 */
class ForecastStrategiesTest {

    private static final Offset<Double> EXACT = within(1e-9);

    private static final double[] S1 = {12, 15, 14, 18, 20, 19, 23, 25, 24, 28, 30, 29};
    /** Four seasons of four weeks. */
    private static final double[] S2 = {10, 14, 8, 25, 16, 22, 14, 35, 15, 27, 18, 40, 24, 30, 22, 49};

    /** 110 weeks: a level that grows half a unit a week plus a pattern that repeats every 52 weeks. */
    private static double yearly(int week) {
        return 100 + week / 2 + ((week % 52) * 7) % 13 - 6;
    }

    private static double[] yearlySeries() {
        double[] series = new double[110];
        for (int week = 0; week < series.length; week++) {
            series[week] = yearly(week);
        }
        return series;
    }

    @Test
    void theMovingAverageIsTheMeanOfTheLastEightWeeksForEveryWeekAhead() {
        ForecastStrategy.Fit fit = new MovingAverage().fit(S1);

        assertThat(fit.forecast(1)).isCloseTo(24.75, EXACT);
        assertThat(fit.forecast(4)).isCloseTo(24.75, EXACT);
        assertThat(fit.deviation()).isCloseTo(5.853834611943424, EXACT);
    }

    @Test
    void withFewerThanEightWeeksTheMovingAverageUsesThoseThereAre() {
        ForecastStrategy.Fit fit = new MovingAverage().fit(new double[] {4, 0, 5});

        assertThat(fit.forecast(1)).isCloseTo(3.0, EXACT);
        assertThat(fit.deviation()).isCloseTo(3.5355339059327378, EXACT);
        assertThat(new MovingAverage().fit(new double[] {7}).forecast(2)).isCloseTo(7.0, EXACT);
        assertThat(new MovingAverage().fit(new double[] {7}).deviation()).isZero();
    }

    @Test
    void holtFollowsLevelAndTrendWithGivenFactors() {
        Holt.Fitted fit = Holt.fit(S1, 0.5, 0.3);

        assertThat(fit.level()).isCloseTo(30.162328272507814, EXACT);
        assertThat(fit.trend()).isCloseTo(1.448350906544531, EXACT);
        assertThat(fit.squaredErrors()).isCloseTo(44.11557502583513, EXACT);
        assertThat(fit.deviation()).isCloseTo(2.002624982499336, EXACT);
    }

    @Test
    void holtChoosesTheFactorsThatForecastTheHistoryBest() {
        Holt.Fitted fit = (Holt.Fitted) new Holt().fit(S1);

        assertThat(fit.alpha()).isEqualTo(0.3);
        assertThat(fit.beta()).isEqualTo(0.9);
        assertThat(fit.squaredErrors()).isCloseTo(39.9891533562821, EXACT);
        assertThat(fit.forecast(1)).isCloseTo(31.964654586838996, EXACT);
        assertThat(fit.forecast(2)).isCloseTo(33.50853464291075, EXACT);
        assertThat(fit.forecast(3)).isCloseTo(35.05241469898251, EXACT);
        assertThat(fit.forecast(4)).isCloseTo(36.59629475505426, EXACT);
        assertThat(fit.deviation()).isCloseTo(1.9066666142364341, EXACT);
    }

    @Test
    void holtWintersFollowsLevelTrendAndSeasonWithGivenFactors() {
        HoltWinters.Fitted fit = HoltWinters.fit(S2, 4, 0.3, 0.1, 0.2);

        assertThat(fit.level()).isCloseTo(34.24774313130955, EXACT);
        assertThat(fit.trend()).isCloseTo(1.4430880786302933, EXACT);
        assertThat(fit.terms()).containsExactly(new double[] {-5.6201190333387085, -0.14086907154998235,
                -8.19885334227372, 11.944252480770464}, EXACT);
        assertThat(fit.squaredErrors()).isCloseTo(143.14668581033322, EXACT);
        assertThat(fit.deviation()).isCloseTo(2.9910981032299535, EXACT);
    }

    @Test
    void holtWintersChoosesItsFactorsAndRepeatsTheSeasonAhead() {
        HoltWinters.Fitted fit = (HoltWinters.Fitted) new HoltWinters(4).fit(S2);

        assertThat(new double[] {fit.alpha(), fit.beta(), fit.gamma()}).containsExactly(0.3, 0.1, 0.1);
        double[] expected = {30.06421345877574, 36.72198120543133, 30.574464531284345, 51.57135431824063,
                35.767738252762385, 42.42550599941797};
        for (int ahead = 1; ahead <= expected.length; ahead++) {
            assertThat(fit.forecast(ahead)).as("week " + ahead).isCloseTo(expected[ahead - 1], EXACT);
        }
        assertThat(fit.deviation()).isCloseTo(2.9468251938840635, EXACT);
    }

    @Test
    void withAYearlyPatternHoltWintersSeesTheSeasonThatHoltCannotSee() {
        double[] history = yearlySeries();
        ForecastStrategy.Fit seasonal = new HoltWinters().fit(history);
        ForecastStrategy.Fit linear = new Holt().fit(history);

        double[] expected = {152.1495446726073, 159.65818130480966, 155.19494624861227, 162.745960351014,
                158.3041803554739, 165.86603222187526, 161.42970249638108, 155.9942711808696};
        double seasonalError = 0;
        double linearError = 0;
        for (int ahead = 1; ahead <= 8; ahead++) {
            assertThat(seasonal.forecast(ahead)).as("week " + ahead).isCloseTo(expected[ahead - 1], within(1e-6));
            seasonalError += Math.abs(seasonal.forecast(ahead) - yearly(109 + ahead));
            linearError += Math.abs(linear.forecast(ahead) - yearly(109 + ahead));
        }
        assertThat(linear.forecast(8)).isCloseTo(160.2412064508708, within(1e-6));
        assertThat(seasonal.deviation()).isCloseTo(3.687342901769743, within(1e-6));
        assertThat(seasonalError).isLessThan(linearError / 1.5);
    }

    @Test
    void everyMethodSaysWhichItIsAndHowManyWeeksItNeeds() {
        assertThat(new MovingAverage().method()).isEqualTo(ForecastMethod.MOVING_AVERAGE);
        assertThat(new Holt().method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(new HoltWinters().method()).isEqualTo(ForecastMethod.HOLT_WINTERS);
        assertThat(new MovingAverage().minimumWeeks()).isEqualTo(1);
        assertThat(new Holt().minimumWeeks()).isEqualTo(2);
        assertThat(new HoltWinters().minimumWeeks()).as("two whole years").isEqualTo(104);
    }

    @Test
    void aMethodRefusesAHistoryThatIsTooShortInsteadOfInventingANumber() {
        assertThatThrownBy(() -> new MovingAverage().fit(new double[0])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new Holt().fit(new double[] {5})).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HoltWinters().fit(new double[103])).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> new HoltWinters(4).fit(new double[7])).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void fittingReadsTheHistoryAndLeavesItAsItWas() {
        double[] history = yearlySeries();
        double[] before = history.clone();

        assertThat(new MovingAverage().fit(history).forecast(1)).isPositive();
        assertThat(new Holt().fit(history).forecast(1)).isPositive();
        assertThat(new HoltWinters().fit(history).forecast(1)).isPositive();

        assertThat(history).containsExactly(before);
    }
}
