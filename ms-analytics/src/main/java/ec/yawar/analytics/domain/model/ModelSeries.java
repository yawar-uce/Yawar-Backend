package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.forecast.SeriesForecast;
import java.time.LocalDate;
import java.util.List;

/**
 * What a model says of one blood type and component.
 *
 * @param lastWeek the Monday of the last week of history it was fitted to; the forecast weeks follow it
 * @param history  what was really asked for in the last weeks it was fitted to, the oldest first, 26 at most
 */
public record ModelSeries(String bloodType, String component, LocalDate lastWeek, SeriesForecast forecast,
        List<Double> history) {

    /** Weeks of history kept to draw before the forecast. */
    public static final int HISTORY_WEEKS = 26;

    public ModelSeries {
        history = List.copyOf(history);
    }

    public boolean is(String otherBloodType, String otherComponent) {
        return bloodType.equals(otherBloodType) && component.equals(otherComponent);
    }
}
