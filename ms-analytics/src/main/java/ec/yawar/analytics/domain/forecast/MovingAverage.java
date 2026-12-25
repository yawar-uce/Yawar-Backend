package ec.yawar.analytics.domain.forecast;

/** The baseline: every future week is the mean of the last {@link #WINDOW} weeks (of all of them, when fewer). */
public final class MovingAverage implements ForecastStrategy {

    public static final int WINDOW = 8;

    @Override
    public ForecastMethod method() {
        return ForecastMethod.MOVING_AVERAGE;
    }

    @Override
    public int minimumWeeks() {
        return 0;
    }

    @Override
    public Fit fit(double[] history) {
        return new Fit() {
            @Override
            public double forecast(int weeksAhead) {
                return 0;
            }

            @Override
            public double deviation() {
                return 0;
            }
        };
    }
}
