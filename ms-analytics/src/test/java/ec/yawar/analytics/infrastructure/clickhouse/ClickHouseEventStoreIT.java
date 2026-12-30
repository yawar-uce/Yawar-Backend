package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.application.ingest.EventStore;
import ec.yawar.analytics.application.ingest.StoreUnavailableException;
import ec.yawar.analytics.domain.event.StoredEvent;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class ClickHouseEventStoreIT extends AbstractAnalyticsIT {

    @Autowired EventStore store;
    @Autowired ObjectMapper mapper;

    @Test
    void anEventIsReadBackAsItWasStored() {
        Map<String, Object> unit = new LinkedHashMap<>();
        unit.put("unitId", "u-1");
        unit.put("fridgeId", null);
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("reservationId", "r-1");
        payload.put("quantity", 2);
        payload.put("note", "comillas \" barra \\ y salto\nde línea");
        payload.put("units", List.of(unit));
        StoredEvent event = new StoredEvent(UUID.randomUUID(), "inventory.units.reserved", "ms-inventory", "r-1",
                9_007_199_254_740_993L, Instant.parse("2089-12-31T23:59:59.123456Z"), 3, "corr-" + UUID.randomUUID(), true,
                payload);

        store.store(List.of(event));

        List<JsonNode> rows = rows("event_id", event.eventId().toString());
        assertThat(rows).hasSize(1);
        JsonNode row = rows.get(0);
        assertThat(row.path("event_type").asString()).isEqualTo("inventory.units.reserved");
        assertThat(row.path("producer").asString()).isEqualTo("ms-inventory");
        assertThat(row.path("aggregate_id").asString()).isEqualTo("r-1");
        assertThat(row.path("aggregate_version").asLong()).isEqualTo(9_007_199_254_740_993L);
        assertThat(row.path("occurred_at").asString()).isEqualTo("2089-12-31T23:59:59.123Z");
        assertThat(row.path("schema_version").asInt()).isEqualTo(3);
        assertThat(row.path("correlation_id").asString()).isEqualTo(event.correlationId());
        assertThat(row.path("known").asBoolean()).isTrue();
        assertThat(mapper.readTree(row.path("payload").asString())).isEqualTo(mapper.valueToTree(payload));
        assertThat(Instant.parse(row.path("stored_at").asString())).isEqualTo(NOW);
    }

    @Test
    void anUnknownEventOfADonorIsStoredWithoutAggregateAndWithoutPayload() {
        StoredEvent event = new StoredEvent(UUID.randomUUID(), "donors.donor.renamed", "ms-donors", "", 4, NOW, 1,
                "corr-" + UUID.randomUUID(), false, Map.of());

        store.store(List.of(event));

        List<JsonNode> rows = rows("event_id", event.eventId().toString());
        assertThat(rows).hasSize(1);
        assertThat(rows.get(0).path("aggregate_id").asString()).isEmpty();
        assertThat(rows.get(0).path("known").asBoolean()).isFalse();
        assertThat(rows.get(0).path("payload").asString()).isEqualTo("{}");
    }

    /** ClickHouse drops repeats when it merges, and it merges when it wants: here it is not allowed to. */
    @Test
    void threeWritesOfTheSameEventCountOneBeforeAndAfterTheMerge() {
        String correlation = "corr-" + UUID.randomUUID();
        UUID id = UUID.randomUUID();
        clickHouse.execute("SYSTEM STOP MERGES events", Map.of());
        try {
            for (int version = 1; version <= 3; version++) {
                moveClockTo(NOW.plusSeconds(version));
                store.store(List.of(new StoredEvent(id, "inventory.stock.critical", "ms-inventory", "b:O_NEG:RBC", 1, NOW,
                        1, correlation, true, Map.of("available", version))));
            }

            assertThat(count("events", correlation)).as("rows on disk, nothing merged yet").isEqualTo(3);
            assertThat(count("events FINAL", correlation)).as("what a query sees").isEqualTo(1);
            assertThat(rows("correlation_id", correlation)).extracting(row -> row.path("payload").asString())
                    .as("the last write is the one that stays").containsExactly("{\"available\":3}");
        } finally {
            clickHouse.execute("SYSTEM START MERGES events", Map.of());
        }
        clickHouse.execute("OPTIMIZE TABLE events FINAL", Map.of());

        assertThat(count("events", correlation)).as("rows on disk after the merge").isEqualTo(1);
        assertThat(count("events FINAL", correlation)).isEqualTo(1);
    }

    /** ClickHouse refuses an INSERT that touches more than a hundred partitions. */
    @Test
    void aBatchSpreadOverMoreThanAHundredMonthsIsStored() {
        String correlation = "corr-" + UUID.randomUUID();
        List<StoredEvent> batch = new ArrayList<>();
        for (int month = 0; month < 130; month++) {
            Instant at = Instant.parse("2060-01-15T10:00:00Z").atOffset(ZoneOffset.UTC).plusMonths(month).toInstant();
            batch.add(new StoredEvent(UUID.randomUUID(), "inventory.unit.expired", "ms-inventory", "u-" + month, 1, at, 1,
                    correlation, true, Map.of()));
        }

        store.store(batch);

        assertThat(count("events FINAL", correlation)).isEqualTo(130);
    }

    @Test
    void whenClickHouseDoesNotAnswerTheStoreSaysNotNow() {
        EventStore nobody = new ClickHouseEventStore(new ClickHouse(new ClickHouseProperties("http://localhost:1",
                DATABASE, USER, PASSWORD, Duration.ofMillis(500), Duration.ofSeconds(1)), mapper), mapper,
                Clock.fixed(NOW, ZoneOffset.UTC));

        assertThatThrownBy(() -> nobody.store(List.of(new StoredEvent(UUID.randomUUID(), "inventory.unit.expired",
                "ms-inventory", "u-1", 1, NOW, 1, "corr-1", true, Map.of()))))
                .isInstanceOf(StoreUnavailableException.class);
    }

    private List<JsonNode> rows(String column, String value) {
        return clickHouse.query("SELECT * FROM events FINAL WHERE toString(" + column + ") = {value:String}",
                Map.of("value", value));
    }

    private long count(String from, String correlation) {
        return clickHouse.query("SELECT count() AS n FROM " + from + " WHERE correlation_id = {c:String}",
                Map.of("c", correlation)).get(0).path("n").asLong();
    }
}
