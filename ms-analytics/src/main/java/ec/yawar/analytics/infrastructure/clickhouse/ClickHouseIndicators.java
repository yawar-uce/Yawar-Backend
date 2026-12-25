package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.domain.indicators.AvailableUnits;
import ec.yawar.analytics.domain.indicators.Dashboard;
import ec.yawar.analytics.domain.indicators.DataSpan;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.indicators.Stock;
import ec.yawar.analytics.infrastructure.config.IndicatorsProperties;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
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

    /** An event is of the demo dataset when it says so itself: {@code demo: true}. */
    private static final String OF_DATASET = "JSONExtractBool(payload, 'demo') = {demo:UInt8}";

    private static final String IN_PERIOD = """
            occurred_at >= parseDateTime64BestEffort({from:String}, 3, 'UTC')
            AND occurred_at < parseDateTime64BestEffort({to:String}, 3, 'UTC')
            """;

    /** The Monday, in the time zone of the network, of the week in which the event happened. */
    private static final String WEEK = "toString(toDate(toStartOfWeek(toTimeZone(occurred_at, 'America/Guayaquil'), 1)))";

    private static final String SPAN = """
            SELECT count() AS n, toUnixTimestamp64Milli(min(occurred_at)) AS since,
                   toUnixTimestamp64Milli(max(stored_at)) AS updated
            FROM events FINAL
            WHERE\s""" + OF_DATASET;

    /** The fictitious demand: its first week, from midnight of its Monday in the network, and its last run. */
    private static final String DEMO_DEMAND_SPAN = """
            SELECT count() AS n,
                   toUnixTimestamp64Milli(toDateTime64(min(week_start), 3, 'America/Guayaquil')) AS since,
                   toUnixTimestamp64Milli(max(generated_at)) AS updated
            FROM demo_demand FINAL
            """;

    private static final String DEMO_DEMAND = """
            SELECT toString(week_start) AS week, sum(units) AS units
            FROM demo_demand FINAL
            WHERE week_start >= toDate({firstWeek:String}) AND week_start <= toDate({lastDay:String})
            GROUP BY week_start
            """;

    private static final String DONATIONS = "SELECT " + WEEK + """
             AS week, count() AS n
            FROM events FINAL
            WHERE event_type = 'appointments.donation.recorded'
              AND ({point:String} = '' OR JSONExtractString(payload, 'pointId') = {point:String})
              AND\s""" + IN_PERIOD + "GROUP BY week";

    private static final String EXPIRY = UnitsSql.UNITS + """
            SELECT countIf(state = 'EXPIRED') AS expired, count() AS ended
            FROM units
            WHERE state IN ('EXPIRED', 'DISCARDED', 'DELIVERED')
              AND ({point:String} = '' OR bank_id = {point:String})
              AND ended_at >= parseDateTime64BestEffort({from:String}, 3, 'UTC')
              AND ended_at < parseDateTime64BestEffort({to:String}, 3, 'UTC')
            """;

    private static final String REQUESTS = "SELECT " + WEEK + """
             AS week, count() AS requests, sum(JSONExtractUInt(payload, 'quantity')) AS units
            FROM events FINAL
            WHERE event_type = 'distribution.request.created'
              AND\s""" + IN_PERIOD + "GROUP BY week";

    /**
     * The hours from the creation of a request to its delivery, of those delivered in the period whose creation is
     * known. The quantiles are exact and interpolate between two values.
     */
    private static final String DELIVERIES = """
            SELECT count() AS delivered, quantileExactInclusive(0.5)(hours) AS median,
                   quantileExactInclusive(0.9)(hours) AS p90
            FROM (
                SELECT JSONExtractString(payload, 'requestId') AS request_id,
                       minIf(occurred_at, event_type = 'distribution.request.created') AS created_at,
                       minIf(occurred_at, event_type = 'distribution.request.delivered') AS delivered_at,
                       countIf(event_type = 'distribution.request.created') AS created,
                       countIf(event_type = 'distribution.request.delivered') AS was_delivered,
                       greatest(0, dateDiff('millisecond', created_at, delivered_at)) / 3600000.0 AS hours
                FROM events FINAL
                WHERE event_type IN ('distribution.request.created', 'distribution.request.delivered')
                GROUP BY request_id
                HAVING created > 0 AND was_delivered > 0
                   AND delivered_at >= parseDateTime64BestEffort({from:String}, 3, 'UTC')
                   AND delivered_at < parseDateTime64BestEffort({to:String}, 3, 'UTC')
            )
            """;

    private static final String ALERTS = """
            SELECT countIf(event_type = 'inventory.stock.critical' AND {demo:UInt8} = 0
                       AND ({point:String} = '' OR JSONExtractString(payload, 'bankId') = {point:String})) AS stock_critical,
                   countIf(event_type = 'coldchain.excursion.detected' AND\s""" + OF_DATASET + """
            ) AS excursions
            FROM events FINAL
            WHERE event_type IN ('inventory.stock.critical', 'coldchain.excursion.detected')
              AND\s""" + IN_PERIOD;

    /** A total published as "fewer than 5" has no value: it adds 0 and marks the sums as a lower bound. */
    private static final String CAMPAIGNS = """
            SELECT countIf(event_type = 'campaigns.campaign.launched') AS launched,
                   countIf(closed) AS closed_campaigns,
                   sumIf(JSONExtractUInt(payload, 'totals', 'invited', 'value'), closed) AS invited,
                   sumIf(JSONExtractUInt(payload, 'totals', 'appointments', 'value'), closed) AS appointments,
                   sumIf(JSONExtractUInt(payload, 'totals', 'donations', 'value'), closed) AS donations,
                   countIf(closed AND (JSONExtractBool(payload, 'totals', 'invited', 'masked')
                       OR JSONExtractBool(payload, 'totals', 'appointments', 'masked')
                       OR JSONExtractBool(payload, 'totals', 'donations', 'masked'))) AS masked
            FROM (
                SELECT event_type, payload, event_type = 'campaigns.campaign.closed' AS closed
                FROM events FINAL
                WHERE event_type IN ('campaigns.campaign.launched', 'campaigns.campaign.closed')
                  AND\s""" + OF_DATASET + " AND " + IN_PERIOD + ")";

    /** Per blood type and component, when each usable unit expires. A unit that is not fully known is left out. */
    private static final String AVAILABLE_UNITS = UnitsSql.UNITS + """
            SELECT blood_type, component, groupArray(toUnixTimestamp64Milli(assumeNotNull(expires_at))) AS expiries
            FROM units
            WHERE state = 'AVAILABLE' AND blood_type != '' AND component != ''
              AND expires_at > parseDateTime64BestEffort({now:String}, 3, 'UTC')
            GROUP BY blood_type, component
            ORDER BY blood_type, component
            """;

    private final ClickHouse clickHouse;
    private final IndicatorsProperties properties;
    /** One turn per query that runs in ClickHouse: the others wait in order. */
    private final Semaphore turns;

    public ClickHouseIndicators(ClickHouse clickHouse, IndicatorsProperties properties) {
        this.clickHouse = clickHouse;
        this.properties = properties;
        this.turns = new Semaphore(properties.getMaxConcurrentReads(), true);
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

    @Override
    public List<AvailableUnits> availableUnits(Dataset dataset, Instant now) {
        if (dataset == Dataset.DEMO) {
            return List.of();
        }
        List<AvailableUnits> units = new ArrayList<>();
        for (JsonNode row : ask(AVAILABLE_UNITS, Map.of("now", millis(now)))) {
            List<Instant> expiries = new ArrayList<>();
            row.get("expiries").forEach(expiry -> expiries.add(Instant.ofEpochMilli(expiry.asLong())));
            units.add(new AvailableUnits(row.get("blood_type").asString(), row.get("component").asString(), expiries));
        }
        return units;
    }

    @Override
    public DataSpan span(Dataset dataset) {
        DataSpan events = spanOf(ask(SPAN, Map.of("demo", demo(dataset))).getFirst());
        if (dataset == Dataset.REAL) {
            return events;
        }
        // The dataset DEMO is the events that say they are demo and the fictitious demand.
        DataSpan demand = spanOf(ask(DEMO_DEMAND_SPAN, Map.of()).getFirst());
        if (events.dataSince() == null || demand.dataSince() == null) {
            return events.dataSince() == null ? demand : events;
        }
        return new DataSpan(
                events.dataSince().isBefore(demand.dataSince()) ? events.dataSince() : demand.dataSince(),
                events.updatedAt().isAfter(demand.updatedAt()) ? events.updatedAt() : demand.updatedAt());
    }

    private static DataSpan spanOf(JsonNode row) {
        if (row.get("n").asLong() == 0) {
            return DataSpan.nothing();
        }
        return new DataSpan(Instant.ofEpochMilli(row.get("since").asLong()),
                Instant.ofEpochMilli(row.get("updated").asLong()));
    }

    @Override
    public Dashboard.Donations donations(Dataset dataset, Period period, UUID pointId) {
        Map<LocalDate, Long> byWeek = new LinkedHashMap<>();
        if (dataset == Dataset.REAL) {
            for (JsonNode row : ask(DONATIONS, parameters(dataset, period, pointId))) {
                byWeek.put(LocalDate.parse(row.get("week").asString()), row.get("n").asLong());
            }
        }
        return Dashboard.Donations.of(period, byWeek);
    }

    @Override
    public Dashboard.Expiry expiry(Dataset dataset, Period period, UUID pointId) {
        if (dataset == Dataset.DEMO) {
            return Dashboard.Expiry.of(0, 0);
        }
        JsonNode row = ask(EXPIRY, parameters(dataset, period, pointId)).getFirst();
        return Dashboard.Expiry.of(row.get("expired").asLong(), row.get("ended").asLong());
    }

    @Override
    public Dashboard.Demand demand(Dataset dataset, Period period) {
        if (dataset == Dataset.DEMO) {
            // The fictitious demand is weekly and has no requests behind it: every week that touches the period
            // counts whole.
            Map<LocalDate, Long> demoByWeek = new LinkedHashMap<>();
            for (JsonNode row : ask(DEMO_DEMAND, Map.of("firstWeek", Period.weekOf(period.from()).toString(),
                    "lastDay", period.to().toString()))) {
                demoByWeek.put(LocalDate.parse(row.get("week").asString()), row.get("units").asLong());
            }
            return Dashboard.Demand.of(period, 0, demoByWeek, 0, null, null);
        }
        Map<String, String> parameters = parameters(dataset, period, null);
        Map<LocalDate, Long> unitsByWeek = new LinkedHashMap<>();
        long requests = 0;
        for (JsonNode row : ask(REQUESTS, parameters)) {
            unitsByWeek.put(LocalDate.parse(row.get("week").asString()), row.get("units").asLong());
            requests += row.get("requests").asLong();
        }
        JsonNode deliveries = ask(DELIVERIES, parameters).getFirst();
        long delivered = deliveries.get("delivered").asLong();
        return Dashboard.Demand.of(period, requests, unitsByWeek, delivered,
                delivered == 0 ? null : deliveries.get("median").asDouble(),
                delivered == 0 ? null : deliveries.get("p90").asDouble());
    }

    @Override
    public Dashboard.Alerts alerts(Dataset dataset, Period period, UUID pointId) {
        JsonNode row = ask(ALERTS, parameters(dataset, period, pointId)).getFirst();
        return new Dashboard.Alerts(row.get("stock_critical").asLong(), row.get("excursions").asLong());
    }

    @Override
    public Dashboard.Campaigns campaigns(Dataset dataset, Period period) {
        JsonNode row = ask(CAMPAIGNS, parameters(dataset, period, null)).getFirst();
        return new Dashboard.Campaigns(row.get("launched").asLong(), row.get("closed_campaigns").asLong(),
                row.get("invited").asLong(), row.get("appointments").asLong(), row.get("donations").asLong(),
                row.get("masked").asLong() > 0);
    }

    private static Map<String, String> parameters(Dataset dataset, Period period, UUID pointId) {
        Map<String, String> parameters = new LinkedHashMap<>();
        parameters.put("demo", demo(dataset));
        parameters.put("from", millis(period.start()));
        parameters.put("to", millis(period.end()));
        parameters.put("point", pointId == null ? "" : pointId.toString());
        return parameters;
    }

    private static String demo(Dataset dataset) {
        return dataset == Dataset.DEMO ? "1" : "0";
    }

    /**
     * Asks ClickHouse when a turn is free. A query that does not get its turn in time is not sent: the request is
     * answered "not now" instead of piling up behind a database that cannot keep up.
     */
    private List<JsonNode> ask(String sql, Map<String, String> parameters) {
        boolean myTurn;
        try {
            myTurn = turns.tryAcquire(properties.getReadWait().toNanos(), TimeUnit.NANOSECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AnalyticsUnavailableException("interrupted while waiting to ask ClickHouse", e);
        }
        if (!myTurn) {
            throw new AnalyticsUnavailableException("too many queries wait for ClickHouse", null);
        }
        try {
            return clickHouse.query(sql, parameters);
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        } finally {
            turns.release();
        }
    }

    /** ISO 8601 in UTC with milliseconds. */
    private static String millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
