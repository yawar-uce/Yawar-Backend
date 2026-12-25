package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** The table of the fictitious demand, as the second migration leaves it in real ClickHouse. */
class DemoDemandTableIT extends AbstractAnalyticsIT {

    @Test
    void theDemoDemandHasATableOfItsOwnKeyedByWeekBloodTypeAndComponent() {
        assertThat(clickHouse.query("""
                SELECT engine, sorting_key FROM system.tables WHERE database = {db:String} AND name = 'demo_demand'
                """, Map.of("db", DATABASE)))
                .extracting(row -> row.path("engine").asString() + " " + row.path("sorting_key").asString())
                .containsExactly("ReplacingMergeTree blood_type, component, week_start");
    }

    @Test
    void itHoldsUnitsPerWeekAndNothingElseOfTheNetwork() {
        assertThat(clickHouse.query("""
                SELECT name, type FROM system.columns WHERE database = {db:String} AND table = 'demo_demand'
                ORDER BY position
                """, Map.of("db", DATABASE)))
                .extracting(row -> row.path("name").asString() + " " + row.path("type").asString())
                .containsExactly("week_start Date", "blood_type LowCardinality(String)",
                        "component LowCardinality(String)", "units UInt32", "seed Int64",
                        "generated_at DateTime64(3, 'UTC')");
    }

    @Test
    void theTableCameWithTheSecondMigration() {
        assertThat(clickHouse.query("SELECT version, name FROM schema_migrations FINAL ORDER BY version", Map.of()))
                .extracting(row -> row.path("version").asInt() + " " + row.path("name").asString())
                .contains("2 demo_demand");
    }
}
