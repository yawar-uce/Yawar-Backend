package ec.yawar.analytics.domain.forecast;

/** Holt-Winters with an additive season: a level, a trend and one term per week of the year. */
public final class HoltWinters implements ForecastStrategy {

    /** Weeks of a year. */
    public static final int YEAR = 52;

    private final int season;

    public HoltWinters() {
        this(YEAR);
    }

    HoltWinters(int season) {
        this.season = season;
    }

    @Override
    public ForecastMethod method() {
        return ForecastMethod.HOLT_WINTERS;
    }

    @Override
    public int minimumWeeks() {
        return 0;
    }

    @Override
    public Fit fit(double[] history) {
        return fit(history, season, 0, 0, 0);
    }

    static Fitted fit(double[] history, int season, double alpha, double beta, double gamma) {
        return new Fitted(0, 0, 0, 0, 0, new double[season], history.length, 0, 0);
    }

    /** Holt-Winters fitted to a history of {@code weeks} weeks. */
    record Fitted(double alpha, double beta, double gamma, double level, double trend, double[] terms, int weeks,
            double squaredErrors, double deviation) implements Fit {

        @Override
        public double forecast(int weeksAhead) {
            return 0;
        }
    }
}
