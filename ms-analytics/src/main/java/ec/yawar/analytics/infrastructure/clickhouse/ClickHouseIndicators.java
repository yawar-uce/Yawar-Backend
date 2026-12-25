package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Stock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;

/** The figures, computed by ClickHouse over the table {@code events}. */
@Component
public class ClickHouseIndicators implements IndicatorsReader {

    /**
     * Per blood type and component, the units in stock. A unit without blood type or component comes in a row with
     * that member empty; an AVAILABLE unit without a known expiry cannot be said to be usable.
     */
    private static final String STOCK = UnitsSql.UNITS + """
            SELECT blood_type, component,
                   countIf(state = 'AVAILABLE' AND expires_at > parseDateTime64BestEffort({now:String}, 3, 'UTC')) AS available,
                   countIf(state = 'RESERVED') AS reserved,
                   countIf(state = 'AVAILABLE' AND expires_at IS NULL) AS undated
            FROM units
            WHERE state IN ('AVAILABLE', 'RESERVED') AND ({point:String} = '' OR bank_id = {point:String})
            GROUP BY blood_type, component
            ORDER BY blood_type, component
            """;

    private final ClickHouse clickHouse;

    public ClickHouseIndicators(ClickHouse clickHouse) {
        this.clickHouse = clickHouse;
    }

    @Override
    public Stock stock(Dataset dataset, UUID pointId, Instant now) {
        if (dataset == Dataset.DEMO) {
            // No unit is fictitious: the demo data are demand only.
            return Stock.empty();
        }
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("now", millis(now));
        parameters.put("point", pointId == null ? "" : pointId.toString());
        List<Stock.Level> items = new ArrayList<>();
        long unknown = 0;
        for (JsonNode row : ask(STOCK, parameters)) {
            long available = row.get("available").asLong();
            long reserved = row.get("reserved").asLong();
            long undated = row.get("undated").asLong();
            String bloodType = row.get("blood_type").asString();
            String component = row.get("component").asString();
            if (bloodType.isEmpty() || component.isEmpty()) {
                unknown += available + reserved + undated;
                continue;
            }
            unknown += undated;
            if (available + reserved > 0) {
                items.add(new Stock.Level(bloodType, component, available, reserved));
            }
        }
        return new Stock(items, unknown);
    }

    private List<JsonNode> ask(String sql, Map<String, String> parameters) {
        try {
            return clickHouse.query(sql, parameters);
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        }
    }

    /** ISO 8601 in UTC with milliseconds. */
    private static String millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
