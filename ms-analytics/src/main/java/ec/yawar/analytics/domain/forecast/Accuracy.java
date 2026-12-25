package ec.yawar.analytics.domain.forecast;

import java.util.List;

/**
 * How far a method was from what really happened in the weeks of a backtest.
 *
 * @param weeks            weeks compared
 * @param mape             mean of |real − forecast| / real over the weeks with demand, as a fraction; null when every
 *                         week had zero demand (a percentage of nothing does not exist)
 * @param mapeSkippedWeeks weeks of zero demand, left out of {@code mape}
 * @param wape             sum of |real − forecast| divided by the sum of the demand; null only when nothing was asked
 *                         for in any of the weeks
 * @param intervalCoverage fraction of the weeks whose real demand fell inside the 80 % interval; null without weeks
 * @param absoluteError    sum of |real − forecast|: what two methods are compared by over the same weeks
 * @param demand           sum of the real demand
 */
public record Accuracy(int weeks, Double mape, int mapeSkippedWeeks, Double wape, Double intervalCoverage,
        double absoluteError, double demand) {

    public static Accuracy of(List<Backtest.Week> weeks) {
        double absolute = 0;
        double demand = 0;
        double percentages = 0;
        int skipped = 0;
        int inside = 0;
        for (Backtest.Week week : weeks) {
            double error = Math.abs(week.actual() - week.forecast().demand());
            absolute += error;
            demand += week.actual();
            if (week.actual() > 0) {
                percentages += error / week.actual();
            } else {
                skipped++;
            }
            inside += week.forecast().holds(week.actual()) ? 1 : 0;
        }
        int withDemand = weeks.size() - skipped;
        return new Accuracy(weeks.size(),
                withDemand > 0 ? percentages / withDemand : null,
                skipped,
                demand > 0 ? absolute / demand : null,
                weeks.isEmpty() ? null : (double) inside / weeks.size(),
                absolute, demand);
    }

    /** The errors of several series as one: every week of every series counts the same. */
    public static Accuracy together(List<Accuracy> parts) {
        int weeks = 0;
        int skipped = 0;
        double absolute = 0;
        double demand = 0;
        double percentages = 0;
        double inside = 0;
        for (Accuracy part : parts) {
            weeks += part.weeks();
            skipped += part.mapeSkippedWeeks();
            absolute += part.absoluteError();
            demand += part.demand();
            percentages += part.mape() == null ? 0 : part.mape() * (part.weeks() - part.mapeSkippedWeeks());
            inside += part.intervalCoverage() == null ? 0 : part.intervalCoverage() * part.weeks();
        }
        return new Accuracy(weeks,
                weeks > skipped ? percentages / (weeks - skipped) : null,
                skipped,
                demand > 0 ? absolute / demand : null,
                weeks > 0 ? inside / weeks : null,
                absolute, demand);
    }
}
