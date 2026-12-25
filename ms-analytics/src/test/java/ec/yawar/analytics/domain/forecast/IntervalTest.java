package ec.yawar.analytics.domain.forecast;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import org.assertj.core.data.Offset;
import org.junit.jupiter.api.Test;

class IntervalTest {

    private static final Offset<Double> EXACT = within(1e-9);

    private static ForecastStrategy.Fit fit(double forecastOfEveryWeek, double deviation) {
        return new ForecastStrategy.Fit() {
            @Override
            public double forecast(int weeksAhead) {
                return forecastOfEveryWeek;
            }

            @Override
            public double deviation() {
                return deviation;
            }
        };
    }

    @Test
    void theIntervalOf80PerCentIsTheDeviationTimesTheNormalValueOnEachSide() {
        // Holt fitted to the first series of the reference: forecast 31.96…, deviation 1.90…
        Interval next = Interval.of(fit(31.964654586838996, 1.9066666142364341), 1);

        assertThat(next.demand()).isCloseTo(31.964654586838996, EXACT);
        assertThat(next.low()).isCloseTo(29.521163002392672, EXACT);
        assertThat(next.high()).isCloseTo(34.408146171285324, EXACT);
    }

    @Test
    void itWidensWithTheSquareRootOfTheWeeksAhead() {
        Interval fourth = Interval.of(fit(36.59629475505426, 1.9066666142364341), 4);

        assertThat(fourth.low()).isCloseTo(31.70931158616161, EXACT);
        assertThat(fourth.high()).isCloseTo(41.48327792394691, EXACT);
    }

    @Test
    void nothingIsEverNegative() {
        Interval low = Interval.of(fit(1, 2), 1);
        assertThat(low.demand()).isEqualTo(1);
        assertThat(low.low()).isZero();
        assertThat(low.high()).isCloseTo(3.563103131089201, EXACT);

        Interval below = Interval.of(fit(-3, 2), 1);
        assertThat(below).isEqualTo(new Interval(0, 0, 0));

        Interval justBelow = Interval.of(fit(-1, 2), 1);
        assertThat(justBelow.demand()).isZero();
        assertThat(justBelow.low()).isZero();
        assertThat(justBelow.high()).isCloseTo(1.563103131089201, EXACT);
    }

    @Test
    void itHoldsAValueBetweenItsEndsBothIncluded() {
        Interval interval = new Interval(5, 2, 8);

        assertThat(interval.holds(2)).isTrue();
        assertThat(interval.holds(8)).isTrue();
        assertThat(interval.holds(5)).isTrue();
        assertThat(interval.holds(1.999)).isFalse();
        assertThat(interval.holds(8.001)).isFalse();
    }
}
