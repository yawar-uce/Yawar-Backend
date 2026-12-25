package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.AbstractAnalyticsIT;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.JsonNode;

/** The migrator against a real ClickHouse. Each test has a history table and tables of its own. */
class ClickHouseMigratorIT extends AbstractAnalyticsIT {

    private String id;
    private String history;

    @BeforeEach
    void names() {
        id = UUID.randomUUID().toString().replace("-", "").substring(0, 12);
        history = "it_history_" + id;
    }

    @AfterEach
    void drop() {
        for (JsonNode table : clickHouse.query("SELECT name FROM system.tables WHERE database = {db:String} "
                + "AND endsWith(name, {id:String})", Map.of("db", DATABASE, "id", id))) {
            clickHouse.execute("DROP TABLE IF EXISTS " + table.path("name").asString(), Map.of());
        }
    }

    @Test
    void eachMigrationIsAppliedOnceAndInOrder() {
        // The second one needs the table of the first: applied in any other order it fails.
        List<Migration> migrations = List.of(alter(2, "one"), create(1, "one"));

        assertThat(migrator(migrations).migrate()).containsExactly(1, 2);
        assertThat(columns("one")).containsExactly("id", "note");
        assertThat(recorded()).containsExactly("1:create_one", "2:alter_one");

        assertThat(migrator(migrations).migrate()).as("a second start").isEmpty();
        assertThat(recorded()).containsExactly("1:create_one", "2:alter_one");
    }

    @Test
    void aNewMigrationIsAppliedOnTopOfTheOldOnes() {
        migrator(List.of(create(1, "one"))).migrate();

        assertThat(migrator(List.of(create(1, "one"), create(2, "two"))).migrate()).containsExactly(2);
        assertThat(tables()).containsExactlyInAnyOrder(history, table("one"), table("two"));
    }

    @Test
    void aMigrationThatChangedAfterItWasAppliedStopsEverything() {
        migrator(List.of(create(1, "one"))).migrate();
        Migration rewritten = Migration.parse("V1__create_one.sql",
                "CREATE TABLE IF NOT EXISTS " + table("one") + " (id UInt32) ENGINE = MergeTree ORDER BY id;");

        assertThatThrownBy(() -> migrator(List.of(rewritten, create(2, "two"))).migrate())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("1").hasMessageContaining("changed");
        assertThat(tables()).as("nothing new was applied").containsExactlyInAnyOrder(history, table("one"));
    }

    @Test
    void aDatabaseNewerThanTheCodeStopsTheService() {
        migrator(List.of(create(1, "one"), create(2, "two"))).migrate();

        assertThatThrownBy(() -> migrator(List.of(create(1, "one"))).migrate())
                .isInstanceOf(IllegalStateException.class).hasMessageContaining("2");
    }

    @Test
    void versionsWithAGapOrARepeatAreRefusedBeforeTheDatabaseIsTouched() {
        assertThatThrownBy(() -> migrator(List.of(create(1, "one"), create(3, "three"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrator(List.of(create(1, "one"), create(1, "again"))))
                .isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> migrator(List.of(create(2, "two")))).isInstanceOf(IllegalArgumentException.class);
        assertThat(tables()).isEmpty();
    }

    @Test
    void aMigrationThatStopsHalfWayIsNotWrittenDownAndIsRunAgainWhole() {
        Migration broken = Migration.parse("V2__half.sql",
                "CREATE TABLE IF NOT EXISTS " + table("half") + " (id UInt64) ENGINE = MergeTree ORDER BY id;\n"
                        + "ALTER TABLE " + table("nowhere") + " ADD COLUMN IF NOT EXISTS x String;");

        assertThatThrownBy(() -> migrator(List.of(create(1, "one"), broken)).migrate())
                .isInstanceOf(ClickHouseQueryException.class);
        assertThat(recorded()).containsExactly("1:create_one");
        assertThat(tables()).contains(table("half"));

        // The table it needed appears (the cause is fixed): the same migration runs again from its first statement.
        clickHouse.execute("CREATE TABLE " + table("nowhere") + " (id UInt64) ENGINE = MergeTree ORDER BY id", Map.of());
        assertThat(migrator(List.of(create(1, "one"), broken)).migrate()).containsExactly(2);
        assertThat(recorded()).containsExactly("1:create_one", "2:half");
        assertThat(columns("nowhere")).containsExactly("id", "x");
    }

    @Test
    void twoReplicasStartingAtOnceLeaveOneRecordPerVersion() throws Exception {
        List<Migration> migrations = List.of(create(1, "one"), alter(2, "one"), create(3, "three"));
        List<Callable<List<Integer>>> replicas = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            replicas.add(() -> migrator(migrations).migrate());
        }

        try (ExecutorService pool = Executors.newFixedThreadPool(4)) {
            for (Future<List<Integer>> replica : pool.invokeAll(replicas)) {
                replica.get();
            }
        }

        assertThat(recorded()).containsExactly("1:create_one", "2:alter_one", "3:create_three");
        assertThat(migrator(migrations).migrate()).isEmpty();
    }

    @Test
    void theServiceHasItsHistoryTableFromTheStart() {
        assertThat(clickHouse.query("SELECT name FROM system.tables WHERE database = {db:String} AND name = {name:String}",
                Map.of("db", DATABASE, "name", ClickHouseMigrator.HISTORY))).hasSize(1);
    }

    private ClickHouseMigrator migrator(List<Migration> migrations) {
        return new ClickHouseMigrator(clickHouse, history, migrations);
    }

    private String table(String name) {
        return "it_" + name + "_" + id;
    }

    private Migration create(int version, String name) {
        return Migration.parse("V" + version + "__create_" + name + ".sql",
                "CREATE TABLE IF NOT EXISTS " + table(name) + " (id UInt64) ENGINE = MergeTree ORDER BY id;");
    }

    private Migration alter(int version, String name) {
        return Migration.parse("V" + version + "__alter_" + name + ".sql",
                "ALTER TABLE " + table(name) + " ADD COLUMN IF NOT EXISTS note String;");
    }

    private List<String> tables() {
        return clickHouse.query("SELECT name FROM system.tables WHERE database = {db:String} AND endsWith(name, {id:String})",
                Map.of("db", DATABASE, "id", id)).stream().map(row -> row.path("name").asString()).toList();
    }

    private List<String> columns(String name) {
        return clickHouse.query("SELECT name FROM system.columns WHERE database = {db:String} AND table = {table:String} "
                + "ORDER BY position", Map.of("db", DATABASE, "table", table(name))).stream()
                .map(row -> row.path("name").asString()).toList();
    }

    /** What the history says, read as the migrator reads it; nothing when the table is not there yet. */
    private List<String> recorded() {
        if (!tables().contains(history)) {
            return List.of();
        }
        return clickHouse.query("SELECT version, name FROM " + history + " FINAL ORDER BY version", Map.of()).stream()
                .map(row -> row.path("version").asInt() + ":" + row.path("name").asString()).toList();
    }
}
