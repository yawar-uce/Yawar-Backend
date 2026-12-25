package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.forecast.DemandHistory;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.LocalDate;
import java.util.List;
import org.springframework.stereotype.Component;

/** The weekly demand of each dataset, each from its own table. */
@Component
public class ClickHouseDemandHistory implements DemandHistory {

    @Override
    public List<WeeklyDemand> weekly(Dataset dataset, LocalDate before) {
        return List.of();
    }
}
