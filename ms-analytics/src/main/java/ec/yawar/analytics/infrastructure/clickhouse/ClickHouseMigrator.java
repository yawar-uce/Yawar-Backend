package ec.yawar.analytics.infrastructure.clickhouse;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Pattern;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import tools.jackson.databind.JsonNode;

/**
 * Applies, in order, the migrations that the database does not have yet, and writes each one down in a history table.
 * A minimal migrator of our own: Flyway only knows ClickHouse through a module kept by its community, with no verified
 * version (ADR of the service).
 *
 * <ul>
 * <li>Versions go 1, 2, 3… without gaps; anything else is refused before the database is touched.</li>
 * <li>A migration that was applied and whose statements changed stops the service: history is never rewritten.</li>
 * <li>A database that has a version this code does not know stops it too (an older image on a newer schema).</li>
 * <li>A migration is written down after its last statement. If it stops half way it is run again whole, so its
 *     statements must be safe to repeat.</li>
 * <li>Two replicas may start at once: both run the same repeatable statements, and the history keeps one row per
 *     version (ReplacingMergeTree, read with FINAL).</li>
 * </ul>
 */
public class ClickHouseMigrator {

    public static final String HISTORY = "schema_migrations";

    private static final Logger log = LoggerFactory.getLogger(ClickHouseMigrator.class);
    private static final Pattern NAME = Pattern.compile("[a-z_][a-z0-9_]*");

    private final ClickHouse clickHouse;
    private final String history;
    private final List<Migration> migrations;

    public ClickHouseMigrator(ClickHouse clickHouse, String historyTable, List<Migration> migrations) {
        if (!NAME.matcher(historyTable).matches()) {
            throw new IllegalArgumentException("Not a table name: " + historyTable);
        }
        List<Migration> ordered = migrations.stream().sorted(Comparator.comparingInt(Migration::version)).toList();
        for (int i = 0; i < ordered.size(); i++) {
            if (ordered.get(i).version() != i + 1) {
                throw new IllegalArgumentException("Migrations must be numbered 1, 2, 3… without gaps or repeats: found "
                        + ordered.stream().map(Migration::version).toList());
            }
        }
        this.clickHouse = clickHouse;
        this.history = historyTable;
        this.migrations = ordered;
    }

    /** The versions applied by this call, in order; empty when the database was up to date. */
    public List<Integer> migrate() {
        clickHouse.execute("CREATE TABLE IF NOT EXISTS " + history + " (version UInt32, name String, checksum String, "
                + "applied_at DateTime64(3, 'UTC')) ENGINE = ReplacingMergeTree ORDER BY version", Map.of());
        Map<Integer, String> applied = new TreeMap<>();
        for (JsonNode row : clickHouse.query("SELECT version, checksum FROM " + history + " FINAL ORDER BY version",
                Map.of())) {
            applied.put(row.path("version").asInt(), row.path("checksum").asString());
        }
        for (Map.Entry<Integer, String> done : applied.entrySet()) {
            Migration known = done.getKey() <= migrations.size() ? migrations.get(done.getKey() - 1) : null;
            if (known == null) {
                throw new IllegalStateException("The database has migration " + done.getKey()
                        + ", which this version of the service does not know");
            }
            if (!known.checksum().equals(done.getValue())) {
                throw new IllegalStateException("Migration " + known.version() + " (" + known.name()
                        + ") changed after it was applied");
            }
        }
        List<Integer> now = new ArrayList<>();
        for (Migration migration : migrations) {
            if (applied.containsKey(migration.version())) {
                continue;
            }
            migration.statements().forEach(statement -> clickHouse.execute(statement, Map.of()));
            clickHouse.execute("INSERT INTO " + history + " (version, name, checksum, applied_at) VALUES "
                    + "({version:UInt32}, {name:String}, {checksum:String}, now64(3))", Map.of(
                    "version", Integer.toString(migration.version()), "name", migration.name(),
                    "checksum", migration.checksum()));
            log.info("ClickHouse migration {} ({}) applied", migration.version(), migration.name());
            now.add(migration.version());
        }
        return now;
    }
}
