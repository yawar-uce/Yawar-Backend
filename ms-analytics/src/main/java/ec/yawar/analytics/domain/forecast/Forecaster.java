package ec.yawar.analytics.domain.forecast;

import java.util.ArrayList;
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
        int weeks = history.length;
        if (weeks < MINIMUM_WEEKS) {
            return SeriesForecast.insufficient(weeks);
        }
        boolean shortHistory = weeks < SHORT_HISTORY;
        // Every week of the backtest is forecast from MINIMUM_WEEKS weeks at least.
        int backtestWeeks = Math.min(BACKTEST_WEEKS, weeks - MINIMUM_WEEKS);
        ForecastStrategy chosen = baseline;
        Accuracy ofBaseline = backtestWeeks > 0 ? Backtest.run(baseline, history, backtestWeeks).accuracy() : null;
        Accuracy ofChosen = ofBaseline;
        if (!shortHistory) {
            for (ForecastStrategy challenger : challengers) {
                if (weeks - backtestWeeks < challenger.minimumWeeks()) {
                    continue;
                }
                Accuracy accuracy = Backtest.run(challenger, history, backtestWeeks).accuracy();
                if (accuracy.absoluteError() < ofChosen.absoluteError()) {
                    chosen = challenger;
                    ofChosen = accuracy;
                }
            }
        }
        return answer(history, chosen, shortHistory, backtestWeeks, ofChosen, chosen == baseline ? null : ofBaseline);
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
        int backtestWeeks = Math.min(BACKTEST_WEEKS, weeks - MINIMUM_WEEKS);
        ForecastStrategy strategy = strategy(method);
        if (weeks - backtestWeeks < strategy.minimumWeeks()) {
            return SeriesForecast.insufficient(weeks);
        }
        Accuracy ofBaseline = backtestWeeks > 0 ? Backtest.run(baseline, history, backtestWeeks).accuracy() : null;
        boolean isBaseline = method == baseline.method();
        Accuracy ofMethod = isBaseline || backtestWeeks == 0 ? ofBaseline
                : Backtest.run(strategy, history, backtestWeeks).accuracy();
        return answer(history, isBaseline ? baseline : strategy, weeks < SHORT_HISTORY, backtestWeeks, ofMethod,
                isBaseline ? null : ofBaseline);
    }

    /** The strategy of a method, as this forecaster uses it. */
    public static ForecastStrategy strategy(ForecastMethod method) {
        return switch (method) {
            case MOVING_AVERAGE -> new MovingAverage();
            case HOLT -> new Holt();
            case HOLT_WINTERS -> new HoltWinters();
        };
    }

    private SeriesForecast answer(double[] history, ForecastStrategy chosen, boolean shortHistory, int backtestWeeks,
            Accuracy ofChosen, Accuracy ofBaseline) {
        ForecastStrategy.Fit fit = chosen.fit(history.clone());
        List<Interval> ahead = new ArrayList<>(HORIZON);
        for (int week = 1; week <= HORIZON; week++) {
            ahead.add(Interval.of(fit, week));
        }
        return new SeriesForecast(ForecastStatus.OK, chosen.method(), fit.parameters(), shortHistory, history.length,
                backtestWeeks, ahead, ofChosen, ofBaseline);
    }
}
