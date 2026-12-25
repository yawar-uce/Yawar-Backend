package ec.yawar.analytics.application.indicators;

import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.Clock;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** The indicators of a period. */
@Service
public class DashboardService {

    private final IndicatorsReader reader;
    private final Clock clock;

    public DashboardService(IndicatorsReader reader, Clock clock) {
        this.reader = reader;
        this.clock = clock;
    }

    public Dashboard dashboard(Dataset dataset, LocalDate from, LocalDate to, UUID pointId) {
        return new Dashboard(dataset, null, null, null, null, null, null, null, null, null, null);
    }
}
