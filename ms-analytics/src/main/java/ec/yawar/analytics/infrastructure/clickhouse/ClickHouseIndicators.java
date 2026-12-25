package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The figures, computed by ClickHouse over the table {@code events}. */
@Component
public class ClickHouseIndicators implements IndicatorsReader {

    private final ClickHouse clickHouse;

    public ClickHouseIndicators(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    @Override
    public Stock stock(Dataset dataset, UUID pointId, Instant now) {
        return Stock.empty();
    }
}
