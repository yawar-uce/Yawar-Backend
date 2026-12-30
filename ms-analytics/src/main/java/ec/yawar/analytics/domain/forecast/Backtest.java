package ec.yawar.analytics.domain.forecast;

import java.util.ArrayList;
import java.util.Arrays;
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
        if (weeks < 1 || history.length - weeks < strategy.minimumWeeks()) {
            throw new IllegalArgumentException("not enough history before the weeks of the backtest");
        }
        List<Week> compared = new ArrayList<>(weeks);
        for (int origin = history.length - weeks; origin < history.length; origin++) {
            // The method is handed a copy that ends where the week to forecast begins: the future is not there to see.
            ForecastStrategy.Fit fit = strategy.fit(Arrays.copyOf(history, origin));
            compared.add(new Week(origin, Interval.of(fit, 1), history[origin]));
        }
        return new Result(List.copyOf(compared), Accuracy.of(compared));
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
