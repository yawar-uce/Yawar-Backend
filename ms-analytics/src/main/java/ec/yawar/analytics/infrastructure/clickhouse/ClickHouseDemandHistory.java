package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.forecast.DemandHistory;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/**
 * The weekly demand of each dataset, each from its own table: REAL from the requests in {@code events} that do not
 * say {@code demo: true}; DEMO from {@code demo_demand} and from nowhere else.
 */
@Component
public class ClickHouseDemandHistory implements DemandHistory {

    /** The week of a request is the one of the moment it was created, in the time zone of the network. */
    private static final String REAL = """
            SELECT toString(toDate(toStartOfWeek(toTimeZone(occurred_at, 'America/Guayaquil'), 1))) AS week,
                   JSONExtractString(payload, 'bloodType') AS blood_type,
                   JSONExtractString(payload, 'component') AS component,
                   sum(JSONExtractUInt(payload, 'quantity')) AS units
            FROM events FINAL
            WHERE event_type = 'distribution.request.created'
              AND JSONExtractBool(payload, 'demo') = 0
              AND occurred_at < parseDateTime64BestEffort({before:String}, 3, 'UTC')
            GROUP BY week, blood_type, component
            ORDER BY blood_type, component, week
            """;

    private static final String DEMO = """
            SELECT toString(week_start) AS week, blood_type, component, units
            FROM demo_demand FINAL
            WHERE week_start < toDate({beforeDay:String})
            ORDER BY blood_type, component, week_start
            """;

    private final ClickHouse clickHouse;

    public ClickHouseDemandHistory(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    @Override
    public List<WeeklyDemand> weekly(Dataset dataset, LocalDate before) {
        List<JsonNode> rows;
        try {
            rows = dataset == Dataset.DEMO
                    ? clickHouse.query(DEMO, Map.of("beforeDay", before.toString()))
                    : clickHouse.query(REAL, Map.of("before", before.atStartOfDay(Period.ZONE).toInstant().toString()));
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        }
        List<WeeklyDemand> demand = new ArrayList<>(rows.size());
        for (JsonNode row : rows) {
            demand.add(new WeeklyDemand(LocalDate.parse(row.get("week").asString()), row.get("blood_type").asString(),
                    row.get("component").asString(), row.get("units").asLong()));
        }
        return demand;
    }
}
