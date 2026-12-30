package ec.yawar.analytics.application.forecast;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.LocalDate;
import java.util.List;

/** The demand of the past, week by week: what the forecast learns from. */
public interface DemandHistory {

    /**
     * The units asked for per week, blood type and component in the whole weeks before {@code before}; a week
     * without demand has no row. REAL comes from the requests of the hospitals; DEMO, from the fictitious demand. One
     * never holds anything of the other.
     *
     * @param before the Monday of the first week left out (the week that is not over)
     * @throws AnalyticsUnavailableException when the history cannot be read now
     */
    List<WeeklyDemand> weekly(Dataset dataset, LocalDate before);
}
