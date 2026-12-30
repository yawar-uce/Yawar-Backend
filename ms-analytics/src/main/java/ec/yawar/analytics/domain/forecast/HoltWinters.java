package ec.yawar.analytics.domain.forecast;

import java.util.Map;

/**
 * Holt-Winters with an additive season: a level, a trend and one term per week of the year, each smoothed
 * exponentially. It needs two whole seasons: the first two give the starting level (the mean of the first), the
 * starting trend (how much the mean grew from the first season to the second, per week) and the starting season terms
 * (how far each week was from the mean of its season, averaged over both). The three smoothing factors are those of a
 * small grid that forecast the history best one week ahead; on a tie, the first of the grid.
 */
public final class HoltWinters implements ForecastStrategy {

    /** Weeks of a year. */
    public static final int YEAR = 52;

    private static final double[] ALPHAS = {0.1, 0.2, 0.3, 0.5};
    private static final double[] BETAS = {0.01, 0.05, 0.1};
    private static final double[] GAMMAS = {0.1, 0.3, 0.5};

    private final int season;

    public HoltWinters() {
        this(YEAR);
    }

    /** @param season weeks after which the pattern repeats; other than a year only to check the arithmetic */
    HoltWinters(int season) {
        this.season = season;
    }

    @Override
    public ForecastMethod method() {
        return ForecastMethod.HOLT_WINTERS;
    }

    @Override
    public int minimumWeeks() {
        return 2 * season;
    }

    @Override
    public Fit fit(double[] history) {
        Fitted best = null;
        for (double alpha : ALPHAS) {
            for (double beta : BETAS) {
                for (double gamma : GAMMAS) {
                    Fitted candidate = fit(history, season, alpha, beta, gamma);
                    if (best == null || candidate.squaredErrors() < best.squaredErrors()) {
                        best = candidate;
                    }
                }
            }
        }
        return best;
    }

    /**
     * The method with given factors.
     *
     * @param alpha smoothing of the level
     * @param beta  smoothing of the trend
     * @param gamma smoothing of the season terms
     */
    static Fitted fit(double[] history, int season, double alpha, double beta, double gamma) {
        if (history.length < 2 * season) {
            throw new IllegalArgumentException("Holt-Winters needs two whole seasons");
        }
        double first = mean(history, 0, season);
        double second = mean(history, season, 2 * season);
        double level = first;
        double trend = (second - first) / season;
        double[] terms = new double[season];
        for (int i = 0; i < season; i++) {
            terms[i] = ((history[i] - first) + (history[season + i] - second)) / 2;
        }
        double squares = 0;
        for (int week = 0; week < history.length; week++) {
            double term = terms[week % season];
            double error = history[week] - (level + trend + term);
            squares += error * error;
            double newLevel = alpha * (history[week] - term) + (1 - alpha) * (level + trend);
            trend = beta * (newLevel - level) + (1 - beta) * trend;
            terms[week % season] = gamma * (history[week] - newLevel) + (1 - gamma) * term;
            level = newLevel;
        }
        return new Fitted(alpha, beta, gamma, level, trend, terms, history.length, squares,
                Math.sqrt(squares / history.length));
    }

    private static double mean(double[] history, int from, int to) {
        double sum = 0;
        for (int i = from; i < to; i++) {
            sum += history[i];
        }
        return sum / (to - from);
    }

    /** Holt-Winters fitted to a history of {@code weeks} weeks. */
    record Fitted(double alpha, double beta, double gamma, double level, double trend, double[] terms, int weeks,
            double squaredErrors, double deviation) implements Fit {

        @Override
        public double forecast(int weeksAhead) {
            return level + weeksAhead * trend + terms[(weeks + weeksAhead - 1) % terms.length];
        }

        @Override
        public Map<String, Double> parameters() {
            return Map.of("alpha", alpha, "beta", beta, "gamma", gamma, "seasonLength", (double) terms.length);
        }
    }
}
