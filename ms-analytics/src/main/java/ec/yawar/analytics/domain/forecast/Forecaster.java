package ec.yawar.analytics.domain.forecast;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/**
 * Forecasts a weekly series with the method that did best in the past, and says how far that method was from what
 * happened in weeks that had no part in choosing it.
 *
 * <ul>
 *   <li>Fewer than {@link #MINIMUM_WEEKS} weeks: {@code INSUFFICIENT_DATA}, not an invented number.</li>
 *   <li>Fewer than {@link #SHORT_HISTORY}: the moving average, and the answer says the history is short.</li>
 *   <li>The last {@link #BACKTEST_WEEKS} weeks only measure. The method is chosen over the {@link #SELECTION_WEEKS}
 *       before them: the moving average (the baseline) against every other method that can forecast all of those from
 *       the history it needs. That is 20 weeks of history for Holt and 120 for Holt-Winters; with fewer, the moving
 *       average stays.</li>
 *   <li>Every method is compared over the SAME weeks, and one replaces the baseline only if its absolute error is
 *       strictly smaller (with the same weeks, that is the order of the WAPE). On a tie the simpler method stays.
 *       The chosen one may do worse than the baseline in the weeks that measure it, and the answer shows both.</li>
 * </ul>
 */
public final class Forecaster {

    /** Weeks forecast ahead. */
    public static final int HORIZON = 4;
    /** The last weeks, set aside to measure the method already chosen. */
    public static final int BACKTEST_WEEKS = 8;
    /** The weeks before those, over which the method is chosen. */
    public static final int SELECTION_WEEKS = 8;
    /** With fewer weeks there is no forecast. */
    public static final int MINIMUM_WEEKS = 4;
    /** With fewer weeks the answer says that the history is short. */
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
        int weeks = history.length;
        if (weeks < MINIMUM_WEEKS) {
            return SeriesForecast.insufficient(weeks);
        }
        return measured(history, choose(history));
    }

    /** The method that did best over the weeks before the ones that measure it, which it is never shown. */
    private ForecastStrategy choose(double[] history) {
        int known = history.length - BACKTEST_WEEKS;
        ForecastStrategy chosen = baseline;
        double least = Double.NaN;
        for (ForecastStrategy challenger : challengers) {
            if (known - SELECTION_WEEKS < Math.max(MINIMUM_WEEKS, challenger.minimumWeeks())) {
                continue;
            }
            double[] before = Arrays.copyOf(history, known);
            if (Double.isNaN(least)) {
                least = errorOf(baseline, before);
            }
            double error = errorOf(challenger, before);
            if (error < least) {
                chosen = challenger;
                least = error;
            }
        }
        return chosen;
    }

    private static double errorOf(ForecastStrategy strategy, double[] history) {
        return Backtest.run(strategy, history, SELECTION_WEEKS).accuracy().absoluteError();
    }

    /**
     * The forecast with a method already decided: that of a model version, fitted to the history of today. Without
     * method, or with fewer weeks than it needs, there is no forecast.
     */
    public SeriesForecast forecast(double[] history, ForecastMethod method) {
        int weeks = history.length;
        if (method == null || weeks < MINIMUM_WEEKS) {
            return SeriesForecast.insufficient(weeks);
        }
        ForecastStrategy strategy = method == baseline.method() ? baseline : strategy(method);
        if (weeks - backtestWeeks(weeks) < strategy.minimumWeeks()) {
            return SeriesForecast.insufficient(weeks);
        }
        return measured(history, strategy);
    }

    /** The strategy of a method, as this forecaster uses it. */
    public static ForecastStrategy strategy(ForecastMethod method) {
        return switch (method) {
            case MOVING_AVERAGE -> new MovingAverage();
            case HOLT -> new Holt();
            case HOLT_WINTERS -> new HoltWinters();
        };
    }

    /** Every week of the backtest is forecast from MINIMUM_WEEKS weeks at least. */
    private static int backtestWeeks(int weeks) {
        return Math.min(BACKTEST_WEEKS, weeks - MINIMUM_WEEKS);
    }

    private SeriesForecast measured(double[] history, ForecastStrategy strategy) {
        int weeks = history.length;
        int backtestWeeks = backtestWeeks(weeks);
        Accuracy ofBaseline = backtestWeeks > 0 ? Backtest.run(baseline, history, backtestWeeks).accuracy() : null;
        boolean isBaseline = strategy == baseline;
        Accuracy ofMethod = isBaseline || backtestWeeks == 0 ? ofBaseline
                : Backtest.run(strategy, history, backtestWeeks).accuracy();
        ForecastStrategy.Fit fit = strategy.fit(history.clone());
        List<Interval> ahead = new ArrayList<>(HORIZON);
        for (int week = 1; week <= HORIZON; week++) {
            ahead.add(Interval.of(fit, week));
        }
        return new SeriesForecast(ForecastStatus.OK, strategy.method(), fit.parameters(), weeks < SHORT_HISTORY, weeks,
                backtestWeeks, ahead, ofMethod, isBaseline ? null : ofBaseline);
    }
}
