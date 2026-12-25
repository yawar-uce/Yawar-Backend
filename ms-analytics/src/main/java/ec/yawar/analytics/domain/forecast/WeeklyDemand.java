package ec.yawar.analytics.domain.forecast;

import java.time.LocalDate;

/**
 * The units of one blood type and component that were asked for in one week.
 *
 * @param weekStart the Monday of the week (America/Guayaquil)
 */
public record WeeklyDemand(LocalDate weekStart, String bloodType, String component, long units) {
}
