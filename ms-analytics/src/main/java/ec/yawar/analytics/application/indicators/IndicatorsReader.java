package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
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
}
