package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * The figures, read from the history of events. Every method throws {@link AnalyticsUnavailableException} when the
 * history cannot be read now: a figure is never replaced by a zero.
 */
public interface IndicatorsReader {

    /**
     * The stock at that moment.
     *
     * @param pointId only the units of this point (the bank of ms-inventory has the same id); null for the network
     */
    Stock stock(Dataset dataset, UUID pointId, Instant now);

    /** Per blood type and component, the AVAILABLE units that have not expired at that moment. */
    List<AvailableUnits> availableUnits(Dataset dataset, Instant now);

    /** Since when there are data of that dataset and when the newest was stored. */
    DataSpan span(Dataset dataset);

    /** Donations recorded in the period, per week; with a point, only those of that point. */
    Dashboard.Donations donations(Dataset dataset, Period period, UUID pointId);

    /** Units whose life ended in the period; with a point, only those of that point. */
    Dashboard.Expiry expiry(Dataset dataset, Period period, UUID pointId);

    /** Requests created in the period and the time to delivery of those delivered in it: always of the network. */
    Dashboard.Demand demand(Dataset dataset, Period period);

    /** Low-stock alerts (with a point, only its own) and cold-chain excursions (always of the network). */
    Dashboard.Alerts alerts(Dataset dataset, Period period, UUID pointId);

    /** Campaigns launched and closed in the period, and the totals of the closed ones. */
    Dashboard.Campaigns campaigns(Dataset dataset, Period period);
}
