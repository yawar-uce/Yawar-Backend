package ec.yawar.analytics.domain.forecast;

/** What is expected of one week and the 80 % interval around it. */
public record Interval(double demand, double low, double high) {

    public static Interval of(ForecastStrategy.Fit fit, int weeksAhead) {
        return new Interval(0, 0, 0);
    }

    public boolean holds(double actual) {
        return false;
    }
}
