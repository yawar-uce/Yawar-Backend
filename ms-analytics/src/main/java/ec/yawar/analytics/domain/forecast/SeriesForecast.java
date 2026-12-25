package ec.yawar.analytics.domain.forecast;

import java.util.List;
import java.util.Map;

/**
 * The forecast of one series (a blood type and component).
 *
 * @param method        null when {@code INSUFFICIENT_DATA}
 * @param parameters    the parameters the method ended with (empty when {@code INSUFFICIENT_DATA})
 * @param shortHistory  fewer than twelve weeks: only the moving average was possible
 * @param weeksUsed     weeks of history the method was fitted to
 * @param backtestWeeks weeks of the backtest: eight, fewer with a short history, zero when there was none
 * @param weeks         the next weeks, the nearest first; empty when {@code INSUFFICIENT_DATA}
 * @param accuracy      errors of the method in the backtest; null without backtest
 * @param baseline      errors of the moving average over the same weeks; null when the method is the moving average
 *                      (they are the same figures) or there was no backtest
 */
public record SeriesForecast(ForecastStatus status, ForecastMethod method, Map<String, Double> parameters,
        boolean shortHistory, int weeksUsed, int backtestWeeks, List<Interval> weeks, Accuracy accuracy,
        Accuracy baseline) {

    public SeriesForecast {
        weeks = List.copyOf(weeks);
        parameters = Map.copyOf(parameters);
    }

    /** Too little history to say a number. */
    public static SeriesForecast insufficient(int weeksOfHistory) {
        return new SeriesForecast(ForecastStatus.INSUFFICIENT_DATA, null, Map.of(),
                weeksOfHistory < Forecaster.SHORT_HISTORY, weeksOfHistory, 0, List.of(), null, null);
    }
}
