package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

class EventsTableIT extends AbstractAnalyticsIT {

    @Test
    void theHistoryDropsRepeatsByEventIdAndIsCutByMonth() {
        List<JsonNode> table = clickHouse.query("SELECT engine, sorting_key, partition_key FROM system.tables "
                + "WHERE database = currentDatabase() AND name = 'events'", Map.of());

        assertThat(table).hasSize(1);
        assertThat(table.get(0).path("engine").asString()).isEqualTo("ReplacingMergeTree");
        assertThat(table.get(0).path("sorting_key").asString()).isEqualTo("event_id");
        assertThat(table.get(0).path("partition_key").asString()).isEqualTo("toYYYYMM(occurred_at)");
    }

    @Test
    void theHistoryHasTheEnvelopeAndThePayloadAndNoColumnForAPerson() {
        List<JsonNode> columns = clickHouse.query("SELECT name, type FROM system.columns "
                + "WHERE database = currentDatabase() AND table = 'events' ORDER BY position", Map.of());

        assertThat(columns).extracting(column -> column.path("name").asString() + " " + column.path("type").asString())
                .containsExactly("event_id UUID", "event_type LowCardinality(String)", "producer LowCardinality(String)",
                        "aggregate_id String", "aggregate_version UInt64", "occurred_at DateTime64(3, 'UTC')",
                        "schema_version UInt32", "correlation_id String", "known Bool", "payload String",
                        "stored_at DateTime64(3, 'UTC')");
    }

    @Test
    void theTableCameWithTheFirstMigration() {
        assertThat(clickHouse.query("SELECT version, name FROM schema_migrations FINAL ORDER BY version", Map.of()))
                .extracting(row -> row.path("version").asInt() + " " + row.path("name").asString())
                .contains("1 events");
    }
}
