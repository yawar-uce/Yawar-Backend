package ec.yawar.analytics.domain.forecast;

/** Holt's linear method: a level and a trend. */
public final class Holt implements ForecastStrategy {

    @Override
    public ForecastMethod method() {
        return ForecastMethod.HOLT;
    }

    @Override
    public int minimumWeeks() {
        return 0;
    }

    @Override
    public Fit fit(double[] history) {
        return fit(history, 0, 0);
    }

    static Fitted fit(double[] history, double alpha, double beta) {
        return new Fitted(0, 0, 0, 0, 0, 0);
    }

    /** Holt fitted to a history. */
    record Fitted(double alpha, double beta, double level, double trend, double squaredErrors, double deviation)
            implements Fit {

        @Override
        public double forecast(int weeksAhead) {
            return 0;
        }
    }
}
