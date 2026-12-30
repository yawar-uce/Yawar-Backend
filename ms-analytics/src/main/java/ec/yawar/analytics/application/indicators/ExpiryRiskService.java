package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.ExpiryRisk;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.OptionalDouble;
import org.springframework.stereotype.Service;

/** The units that will probably expire before they are used, as of now. */
@Service
public class ExpiryRiskService {

    private final IndicatorsReader reader;
    private final DemandForecast forecast;
    private final Clock clock;
    private final ShortMemory<Dataset, ExpiryRisk> memory;

    public ExpiryRiskService(IndicatorsReader reader, DemandForecast forecast, Clock clock,
            IndicatorsSettings settings) {
        this.reader = reader;
        this.forecast = forecast;
        this.clock = clock;
        this.memory = new ShortMemory<>(settings::cacheTtl, System::nanoTime);
    }

    /** @throws AnalyticsUnavailableException the history cannot be read now */
    public ExpiryRisk expiryRisk(Dataset dataset) {
        return memory.get(dataset, () -> read(dataset));
    }

    private ExpiryRisk read(Dataset dataset) {
        Instant now = clock.instant();
        DataSpan span = reader.span(dataset);
        List<AvailableUnits> units = reader.availableUnits(dataset, now);
        return ExpiryRisk.of(dataset, span, units, series -> {
            OptionalDouble weekly = forecast.weeklyDemand(dataset, series.bloodType(), series.component());
            return weekly.isPresent() ? weekly.getAsDouble() : null;
        }, now);
    }
}
