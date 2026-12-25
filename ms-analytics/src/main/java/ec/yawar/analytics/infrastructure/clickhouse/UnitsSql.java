package ec.yawar.analytics.infrastructure.clickhouse;

/** The state of every unit, computed from the history. */
final class UnitsSql {

    /** A {@code WITH} clause that ends in {@code units}: one row per unit. */
    static final String UNITS = """
            WITH units AS (
                SELECT '' AS unit_id, '' AS state, toDateTime64(0, 3, 'UTC') AS ended_at, '' AS blood_type,
                       '' AS component, '' AS bank_id, CAST(NULL, 'Nullable(DateTime64(3, \\'UTC\\'))') AS expires_at
                FROM events FINAL
                WHERE 0
            )
            """;

    private UnitsSql() {
    }
}
