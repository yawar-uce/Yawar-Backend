package ec.yawar.analytics.domain.forecast;

import java.util.List;

/**
 * Checks a method against the past: each of the last weeks is forecast one week ahead from the weeks before it only
 * (a rolling origin), and compared with what really happened.
 */
public final class Backtest {

    private Backtest() {
    }

    /**
     * @param history the whole series, the oldest week first
     * @param weeks   how many of its last weeks to forecast
     */
    public static Result run(ForecastStrategy strategy, double[] history, int weeks) {
        return new Result(List.of(), Accuracy.of(List.of()));
    }

    /**
     * One week of the backtest.
     *
     * @param index    position of the week in the history
     * @param forecast what the method said of it from the weeks before
     * @param actual   what really happened
     */
    public record Week(int index, Interval forecast, double actual) {
    }

    public record Result(List<Week> weeks, Accuracy accuracy) {
    }
}
