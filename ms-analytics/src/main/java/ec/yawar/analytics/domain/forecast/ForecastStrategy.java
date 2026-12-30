package ec.yawar.analytics.domain.forecast;

import java.util.Map;

/**
 * A way to forecast a weekly series from its own past (Strategy). Every implementation is plain arithmetic of this
 * service: no library decides a number.
 */
public interface ForecastStrategy {

    ForecastMethod method();

    /** Weeks of history it needs to say anything. */
    int minimumWeeks();

    /**
     * Fits the method to a history, the oldest week first. Only that history is read: nothing after it exists.
     *
     * @throws IllegalArgumentException with fewer weeks than {@link #minimumWeeks()}
     */
    Fit fit(double[] history);

    /** A method fitted to one history. */
    interface Fit {

        /** The expected value {@code weeksAhead} weeks after the last one of the history (1 is the next week). */
        double forecast(int weeksAhead);

        /**
         * How far the method was from the history when it forecast each week from those before it: the root of the
         * mean of the squared errors one week ahead. Zero when there is nothing to compare.
         */
        double deviation();

        /** The parameters the method ended with, by name: what a model version keeps of it. */
        default Map<String, Double> parameters() {
            return Map.of();
        }
    }
}
