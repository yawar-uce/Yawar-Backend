package ec.yawar.analytics.domain.forecast;

/**
 * What is expected of one week and the 80 % interval around it. Nothing is ever negative: nobody asks for less than
 * no blood.
 */
public record Interval(double demand, double low, double high) {

    /** The standard normal value that leaves 10 % on each side. */
    static final double Z_80 = 1.2815515655446004;

    /**
     * The interval of a fitted method {@code weeksAhead} weeks ahead: its deviation one week ahead, widened with the
     * square root of the distance (the errors of consecutive weeks add up).
     */
    public static Interval of(ForecastStrategy.Fit fit, int weeksAhead) {
        double forecast = fit.forecast(weeksAhead);
        double half = Z_80 * fit.deviation() * Math.sqrt(weeksAhead);
        double low = Math.max(0, forecast - half);
        return new Interval(Math.max(0, forecast), low, Math.max(low, forecast + half));
    }

    public boolean holds(double actual) {
        return low <= actual && actual <= high;
    }
}
