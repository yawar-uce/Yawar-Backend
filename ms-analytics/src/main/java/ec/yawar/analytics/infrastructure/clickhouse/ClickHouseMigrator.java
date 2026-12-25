package ec.yawar.analytics.infrastructure.clickhouse;

import java.util.List;

/** Applies the migrations that the database does not have yet. */
public class ClickHouseMigrator {

    public static final String HISTORY = "schema_migrations";

    public ClickHouseMigrator(ClickHouse clickHouse, String historyTable, List<Migration> migrations) {
    }

    public List<Integer> migrate() {
        return List.of();
    }
}
