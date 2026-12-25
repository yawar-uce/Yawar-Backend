package ec.yawar.analytics.domain.forecast;

import java.util.Map;

/** The baseline: every future week is the mean of the last {@link #WINDOW} weeks (of all of them, when fewer). */
public final class MovingAverage implements ForecastStrategy {

    public static final int WINDOW = 8;

    @Override
    public ForecastMethod method() {
        return ForecastMethod.MOVING_AVERAGE;
    }

    @Override
    public int minimumWeeks() {
        return 1;
    }

    @Override
    public Fit fit(double[] history) {
        if (history.length < minimumWeeks()) {
            throw new IllegalArgumentException("the moving average needs one week at least");
        }
        double squares = 0;
        for (int week = 1; week < history.length; week++) {
            double error = history[week] - meanBefore(history, week);
            squares += error * error;
        }
        double mean = meanBefore(history, history.length);
        double deviation = history.length > 1 ? Math.sqrt(squares / (history.length - 1)) : 0;
        return new Fit() {
            @Override
            public double forecast(int weeksAhead) {
                return mean;
            }

            @Override
            public double deviation() {
                return deviation;
            }

            @Override
            public Map<String, Double> parameters() {
                return Map.of("window", (double) WINDOW);
            }
        };
    }

    /** The mean of the weeks of the window that end just before {@code week}. */
    private static double meanBefore(double[] history, int week) {
        int from = Math.max(0, week - WINDOW);
        double sum = 0;
        for (int i = from; i < week; i++) {
            sum += history[i];
        }
        return sum / (week - from);
    }
}
