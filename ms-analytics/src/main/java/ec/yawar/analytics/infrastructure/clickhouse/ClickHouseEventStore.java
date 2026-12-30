package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.ingest.EventStore;
import ec.yawar.analytics.application.ingest.StoreRejectedException;
import ec.yawar.analytics.application.ingest.StoreUnavailableException;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Clock;
import java.time.Instant;
import java.time.YearMonth;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The history in the table {@code events} of ClickHouse. One INSERT per month of the batch (a batch is nearly always
 * of one month): ClickHouse refuses an INSERT that touches more than a hundred partitions.
 */
@Component
public class ClickHouseEventStore implements EventStore {

    static final String TABLE = "events";

    /**
     * Codes of ClickHouse that blame the data: it cannot be read as the type of its column. Any other refusal (a
     * missing table, too many parts, a full disk) says nothing about the events, so it is "not now": they wait.
     */
    private static final Set<Integer> WRONG_DATA = Set.of(6, 26, 27, 38, 41, 53, 69, 70, 72, 117, 131, 376);

    private final ClickHouse clickHouse;
    private final ObjectMapper mapper;
    private final Clock clock;

    public ClickHouseEventStore(ClickHouse clickHouse, ObjectMapper mapper, Clock clock) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public void store(List<StoredEvent> events) {
        Instant storedAt = clock.instant();
        Map<YearMonth, List<ObjectNode>> months = new LinkedHashMap<>();
        for (StoredEvent event : events) {
            months.computeIfAbsent(YearMonth.from(event.occurredAt().atOffset(ZoneOffset.UTC)), month -> new ArrayList<>())
                    .add(row(event, storedAt));
        }
        try {
            months.values().forEach(rows -> clickHouse.insert(TABLE, rows));
        } catch (ClickHouseQueryException e) {
            if (WRONG_DATA.contains(e.code())) {
                throw new StoreRejectedException("ClickHouse refuses the events (code " + e.code() + ")", e);
            }
            throw new StoreUnavailableException("ClickHouse cannot store events (code " + e.code() + ")", e);
        } catch (ClickHouseUnavailableException e) {
            throw new StoreUnavailableException("ClickHouse is not available", e);
        }
    }

    private ObjectNode row(StoredEvent event, Instant storedAt) {
        ObjectNode row = mapper.createObjectNode();
        row.put("event_id", event.eventId().toString());
        row.put("event_type", event.eventType());
        row.put("producer", event.producer());
        row.put("aggregate_id", event.aggregateId());
        row.put("aggregate_version", event.aggregateVersion());
        row.put("occurred_at", millis(event.occurredAt()));
        row.put("schema_version", event.schemaVersion());
        row.put("correlation_id", event.correlationId());
        row.put("known", event.known());
        row.put("payload", mapper.writeValueAsString(event.payload()));
        row.put("stored_at", millis(storedAt));
        return row;
    }

    /** ISO 8601 in UTC with milliseconds, which is what the columns hold. */
    private static String millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
