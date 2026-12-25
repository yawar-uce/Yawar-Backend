package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.publication.PublicationStore;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * What waits to be published, in ClickHouse and nowhere else. A message is one row per id; marking it as published is
 * the same row again with a higher {@code revision}, and every read is {@code FINAL}.
 */
@Component
public class ClickHousePublicationStore implements PublicationStore {

    private static final TypeReference<LinkedHashMap<String, Object>> MEMBERS = new TypeReference<>() {
    };

    private final ClickHouse clickHouse;
    private final ObjectMapper mapper;

    public ClickHousePublicationStore(ClickHouse clickHouse, ObjectMapper mapper) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
    }

    @Override
    public boolean add(Publication publication) {
        long kept = ask(() -> clickHouse.query(
                "SELECT count() AS kept FROM publications FINAL WHERE event_id = {id:String}",
                Map.of("id", publication.eventId().toString()))).getFirst().get("kept").asLong();
        if (kept > 0) {
            return false;
        }
        write(publication, null);
        return true;
    }

    @Override
    public List<Publication> pending(int limit) {
        return ask(() -> clickHouse.query("""
                SELECT event_id, event_type, aggregate_id, aggregate_version,
                       toUnixTimestamp64Milli(occurred_at) AS occurred, correlation_id, payload
                FROM publications FINAL
                WHERE published_at IS NULL
                ORDER BY occurred_at, event_id
                LIMIT {limit:UInt32}
                """, Map.of("limit", String.valueOf(limit)))).stream().map(this::publication).toList();
    }

    @Override
    public void published(Publication publication, Instant at) {
        write(publication, at);
    }

    private void write(Publication publication, Instant publishedAt) {
        ObjectNode row = mapper.createObjectNode();
        row.put("event_id", publication.eventId().toString());
        row.put("event_type", publication.eventType());
        row.put("aggregate_id", publication.aggregateId());
        row.put("aggregate_version", publication.aggregateVersion());
        row.put("occurred_at", millis(publication.occurredAt()));
        row.put("correlation_id", publication.correlationId());
        row.put("payload", mapper.writeValueAsString(publication.payload()));
        row.put("published_at", publishedAt == null ? null : millis(publishedAt));
        row.put("revision", publishedAt == null ? 1 : 2);
        ask(() -> {
            clickHouse.insert("publications", List.of(row));
            return null;
        });
    }

    private Publication publication(JsonNode row) {
        return new Publication(UUID.fromString(row.get("event_id").asString()), row.get("event_type").asString(),
                row.get("aggregate_id").asString(), row.get("aggregate_version").asInt(),
                Instant.ofEpochMilli(row.get("occurred").asLong()), row.get("correlation_id").asString(),
                mapper.readValue(row.get("payload").asString(), MEMBERS));
    }

    private static <T> T ask(Supplier<T> question) {
        try {
            return question.get();
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        }
    }

    private static String millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }
}
