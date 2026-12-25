package ec.yawar.analytics.domain.forecast;

import java.util.Map;

/**
 * Holt's linear method: a level and a trend, each smoothed exponentially. The two smoothing factors are the pair of
 * the grid 0.1 … 0.9 that forecast the history best one week ahead (least sum of squared errors; on a tie, the first
 * of the grid).
 */
public final class Holt implements ForecastStrategy {

    @Override
    public ForecastMethod method() {
        return ForecastMethod.HOLT;
    }

    @Override
    public int minimumWeeks() {
        return 2;
    }

    @Override
    public Fit fit(double[] history) {
        Fitted best = null;
        for (int a = 1; a <= 9; a++) {
            for (int b = 1; b <= 9; b++) {
                Fitted candidate = fit(history, a / 10.0, b / 10.0);
                if (best == null || candidate.squaredErrors() < best.squaredErrors()) {
                    best = candidate;
                }
            }
        }
        return best;
    }

    /**
     * The method with given factors. It starts with the first week as the level and the first difference as the trend.
     *
     * @param alpha smoothing of the level
     * @param beta  smoothing of the trend
     */
    static Fitted fit(double[] history, double alpha, double beta) {
        if (history.length < 2) {
            throw new IllegalArgumentException("Holt needs two weeks at least");
        }
        double level = history[0];
        double trend = history[1] - history[0];
        double squares = 0;
        for (int week = 1; week < history.length; week++) {
            double error = history[week] - (level + trend);
            squares += error * error;
            double newLevel = alpha * history[week] + (1 - alpha) * (level + trend);
            trend = beta * (newLevel - level) + (1 - beta) * trend;
            level = newLevel;
        }
        return new Fitted(alpha, beta, level, trend, squares, Math.sqrt(squares / (history.length - 1)));
    }

    /** Holt fitted to a history. */
    record Fitted(double alpha, double beta, double level, double trend, double squaredErrors, double deviation)
            implements Fit {

        @Override
        public double forecast(int weeksAhead) {
            return level + weeksAhead * trend;
        }

        @Override
        public Map<String, Double> parameters() {
            return Map.of("alpha", alpha, "beta", beta);
        }
    }
}
