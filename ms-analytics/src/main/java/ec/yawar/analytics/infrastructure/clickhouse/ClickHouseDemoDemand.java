package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.demo.DemoDemandStore;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.util.List;
import org.springframework.stereotype.Component;

/** The fictitious demand in the table {@code demo_demand}: never in {@code events}. */
@Component
public class ClickHouseDemoDemand implements DemoDemandStore {

    static final String TABLE = "demo_demand";

    @Override
    public void replaceWith(List<WeeklyDemand> demand, long seed) {
        // Nothing yet.
    }
}
