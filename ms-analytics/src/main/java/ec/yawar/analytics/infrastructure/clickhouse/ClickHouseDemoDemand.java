package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.demo.DemoDemandStore;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import java.time.Clock;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/** The fictitious demand in the table {@code demo_demand}: never in {@code events}. */
@Component
public class ClickHouseDemoDemand implements DemoDemandStore {

    static final String TABLE = "demo_demand";

    private final ClickHouse clickHouse;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ClickHouseDemoDemand(ClickHouse clickHouse, ObjectMapper mapper, Clock clock) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public void replaceWith(List<WeeklyDemand> demand, long seed) {
        String generatedAt = clock.instant().truncatedTo(ChronoUnit.MILLIS).toString();
        List<ObjectNode> rows = new ArrayList<>(demand.size());
        for (WeeklyDemand week : demand) {
            ObjectNode row = mapper.createObjectNode();
            row.put("week_start", week.weekStart().toString());
            row.put("blood_type", week.bloodType());
            row.put("component", week.component());
            row.put("units", week.units());
            row.put("seed", seed);
            row.put("generated_at", generatedAt);
            rows.add(row);
        }
        // Emptied first: weeks of an older run that the new one does not have must not stay.
        clickHouse.execute("TRUNCATE TABLE " + TABLE, Map.of());
        clickHouse.insert(TABLE, rows);
    }
}
