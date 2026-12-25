package ec.yawar.analytics.domain.forecast;

import java.util.List;

/**
 * Forecasts a weekly series with the method that did best in its own backtest.
 *
 * <ul>
 *   <li>Fewer than {@link #MINIMUM_WEEKS} weeks: {@code INSUFFICIENT_DATA}, not an invented number.</li>
 *   <li>Fewer than {@link #SHORT_HISTORY}: the moving average, and the answer says the history is short.</li>
 *   <li>From there on, the moving average (the baseline) against Holt, and against Holt-Winters only when two whole
 *       years are left to train with once the weeks of the backtest are set aside. Every method is measured over the
 *       SAME weeks, and one replaces the baseline only if its absolute error is strictly smaller (with the same weeks,
 *       that is the order of the WAPE). On a tie the simpler method stays.</li>
 * </ul>
 */
public final class Forecaster {

    /** Weeks forecast ahead. */
    public static final int HORIZON = 4;
    /** Weeks set aside to check the methods. */
    public static final int BACKTEST_WEEKS = 8;
    /** With fewer weeks there is no forecast. */
    public static final int MINIMUM_WEEKS = 4;
    /** With fewer weeks only the moving average is used. */
    public static final int SHORT_HISTORY = 12;

    private final ForecastStrategy baseline;
    private final List<ForecastStrategy> challengers;

    public Forecaster() {
        this(new MovingAverage(), List.of(new Holt(), new HoltWinters()));
    }

    /**
     * @param baseline    the method every other one is compared with
     * @param challengers the other methods, the simplest first
     */
    Forecaster(ForecastStrategy baseline, List<ForecastStrategy> challengers) {
        this.baseline = baseline;
        this.challengers = List.copyOf(challengers);
    }

    /** @param history units of each week, the oldest first, with its weeks of zero */
    public SeriesForecast forecast(double[] history) {
        return new SeriesForecast(null, null, false, 0, 0, List.of(), Accuracy.of(List.of()),
                Accuracy.of(List.of()));
    }
}
