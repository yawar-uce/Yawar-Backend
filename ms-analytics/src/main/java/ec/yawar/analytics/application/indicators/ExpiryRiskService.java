package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.ExpiryRisk;
import java.time.Clock;
import java.util.List;
import org.springframework.stereotype.Service;

/** The units that will probably expire before they are used, as of now. */
@Service
public class ExpiryRiskService {

    private final IndicatorsReader reader;
    private final DemandForecast forecast;
    private final Clock clock;

    public ExpiryRiskService(IndicatorsReader reader, DemandForecast forecast, Clock clock) {
        this.reader = reader;
        this.forecast = forecast;
        this.clock = clock;
    }

    /** @throws AnalyticsUnavailableException the history cannot be read now */
    public ExpiryRisk expiryRisk(Dataset dataset) {
        return new ExpiryRisk(dataset, null, null, null, 0, List.of());
    }
}
