package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.FridgeDashboard;
import ec.yawar.coldchain.domain.Component;
import ec.yawar.coldchain.domain.ExcursionStatus;
import ec.yawar.coldchain.domain.Fridge;
import ec.yawar.coldchain.domain.FridgeStatus;
import ec.yawar.coldchain.domain.TemperatureRange;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The dashboard read models. The status is a {@code CASE} over the last reading ({@code fridge_last_reading}, a primary
 * key lookup per fridge, never the hypertable) and the open excursion (the partial unique index), evaluated by the
 * database so that the list, the filter by status, the detail and the counts of the summary cannot disagree. Every
 * query is bounded by the number of fridges, or by one page of them.
 */
@Repository
class JdbcFridgeDashboard implements FridgeDashboard {

    /**
     * One row per fridge with everything the status needs. {@code :staleBefore} is "now minus the staleness limit": a
     * reading exactly that old is still fresh. A fridge outside its range is an excursion even if the excursion has not
     * been opened yet (a positive {@code alert-after}); an open excursion wins over silence.
     */
    private static final String DASHBOARD = """
            WITH base AS (
                SELECT f.id, f.label, f.location_id, f.component, f.temp_min, f.temp_max, f.demo, f.created_at,
                       lr.ts AS last_ts, lr.temperature AS last_temperature,
                       e.id AS open_id, e.started_at AS open_started_at, e.exceeded_at AS open_exceeded_at,
                       (lr.ts IS NULL OR lr.ts < :staleBefore) AS silent
                FROM fridge f
                LEFT JOIN fridge_last_reading lr ON lr.fridge_id = f.id
                LEFT JOIN excursion e ON e.fridge_id = f.id AND e.status = 'OPEN'
            ), dash AS (
                SELECT base.*,
                       CASE WHEN open_id IS NOT NULL THEN 'EXCURSION'
                            WHEN silent THEN 'NO_DATA'
                            WHEN last_temperature < temp_min OR last_temperature > temp_max THEN 'EXCURSION'
                            ELSE 'IN_RANGE' END AS status
                FROM base
            )
            """;

    private static final String COLUMNS = """
            SELECT id, label, location_id, component, temp_min, temp_max, demo, created_at, last_ts, last_temperature,
                   open_id, open_started_at, open_exceeded_at, silent, status
            FROM dash
            """;

    private static final String OVERVIEW = DASHBOARD + """
            SELECT count(*) AS fridges,
                   count(*) FILTER (WHERE status = 'IN_RANGE') AS in_range,
                   count(*) FILTER (WHERE status = 'EXCURSION') AS excursion,
                   count(*) FILTER (WHERE status = 'NO_DATA') AS no_data,
                   count(*) FILTER (WHERE silent) AS silent,
                   count(*) FILTER (WHERE open_id IS NOT NULL) AS open_excursions,
                   count(*) FILTER (WHERE open_exceeded_at IS NOT NULL) AS open_exceeded,
                   (SELECT count(*) FROM excursion x WHERE x.started_at >= :since) AS started_recent
            FROM dash
            """;

    private final JdbcClient jdbc;

    JdbcFridgeDashboard(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * {@code total} and {@code items} must come from the same snapshot, so a reading or an excursion that lands between
     * the two statements cannot make a page disagree with its count. The use case opens that read-only REPEATABLE READ
     * transaction ({@code FridgeDashboardUseCase#list}) and this method joins it: the isolation declared here only
     * applies when the adapter is the entry point of the transaction (a REQUIRED method that joins an existing
     * transaction does not change its isolation).
     */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FridgePage list(FridgeStatus status, int page, int size, Freshness freshness) {
        String filter = status == null ? "" : "WHERE status = :status ";
        var count = jdbc.sql(DASHBOARD + "SELECT count(*) FROM dash " + filter)
                .param("staleBefore", Timestamp.from(freshness.staleBefore()));
        var rows = jdbc.sql(DASHBOARD + COLUMNS + filter + "ORDER BY lower(label), id LIMIT :size OFFSET :offset")
                .param("staleBefore", Timestamp.from(freshness.staleBefore())).param("size", size)
                .param("offset", (long) page * size);
        if (status != null) {
            count = count.param("status", status.name());
            rows = rows.param("status", status.name());
        }
        long total = count.query(Long.class).single();
        List<FridgeSummary> items = rows.query((rs, n) -> summary(rs, freshness.now())).list();
        return new FridgePage(items, page, size, total);
    }

    @Override
    public Optional<FridgeSummary> find(UUID id, Freshness freshness) {
        return jdbc.sql(DASHBOARD + COLUMNS + "WHERE id = :id").param("staleBefore", Timestamp.from(freshness.staleBefore()))
                .param("id", id).query((rs, n) -> summary(rs, freshness.now())).optional();
    }

    @Override
    public Overview overview(Freshness freshness) {
        return jdbc.sql(OVERVIEW).param("staleBefore", Timestamp.from(freshness.staleBefore()))
                .param("since", Timestamp.from(freshness.now().minus(Duration.ofHours(24))))
                .query((rs, n) -> new Overview(freshness.now(), rs.getLong("fridges"), rs.getLong("in_range"),
                        rs.getLong("excursion"), rs.getLong("no_data"), rs.getLong("silent"),
                        rs.getLong("open_excursions"), rs.getLong("open_exceeded"), rs.getLong("started_recent")))
                .single();
    }

    /** Like {@link #list}: the use case opens the REPEATABLE READ snapshot of the total and the page, this joins it. */
    @Override
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExcursionPage excursions(UUID fridgeId, ExcursionStatus status, Instant from, Instant to, int page, int size,
            Instant now) {
        String where = "FROM excursion WHERE fridge_id = :fridge AND started_at >= :from AND started_at < :to"
                + (status == null ? "" : " AND status = :status");
        var count = jdbc.sql("SELECT count(*) " + where).param("fridge", fridgeId).param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to));
        var rows = jdbc.sql("SELECT id, status, started_at, ended_at, exceeded_at, "
                + "(SELECT f.demo FROM fridge f WHERE f.id = fridge_id) AS demo " + where
                + " ORDER BY started_at DESC, id LIMIT :size OFFSET :offset").param("fridge", fridgeId)
                .param("from", Timestamp.from(from)).param("to", Timestamp.from(to)).param("size", size)
                .param("offset", (long) page * size);
        if (status != null) {
            count = count.param("status", status.name());
            rows = rows.param("status", status.name());
        }
        long total = count.query(Long.class).single();
        List<ExcursionItem> items = rows.query((rs, n) -> {
            Instant started = rs.getTimestamp("started_at").toInstant();
            Timestamp ended = rs.getTimestamp("ended_at");
            Timestamp exceeded = rs.getTimestamp("exceeded_at");
            Instant until = ended == null ? now : ended.toInstant();
            return new ExcursionItem(rs.getObject("id", UUID.class), ExcursionStatus.valueOf(rs.getString("status")),
                    started, ended == null ? null : ended.toInstant(), exceeded != null,
                    exceeded == null ? null : exceeded.toInstant(), Math.max(0, Duration.between(started, until).toSeconds()),
                    rs.getBoolean("demo"));
        }).list();
        return new ExcursionPage(items, page, size, total);
    }

    private static FridgeSummary summary(ResultSet rs, Instant now) throws SQLException {
        Fridge fridge = new Fridge(rs.getObject("id", UUID.class), rs.getString("label"),
                rs.getObject("location_id", UUID.class), Component.valueOf(rs.getString("component").toUpperCase()),
                TemperatureRange.of(rs.getDouble("temp_min"), rs.getDouble("temp_max")), rs.getBoolean("demo"));
        Timestamp lastTs = rs.getTimestamp("last_ts");
        LastReading last = lastTs == null ? null
                : new LastReading(lastTs.toInstant(), rs.getDouble("last_temperature"));
        UUID openId = rs.getObject("open_id", UUID.class);
        OpenExcursion open = null;
        if (openId != null) {
            Instant started = rs.getTimestamp("open_started_at").toInstant();
            Timestamp exceeded = rs.getTimestamp("open_exceeded_at");
            open = new OpenExcursion(openId, started, exceeded != null,
                    exceeded == null ? null : exceeded.toInstant(), Math.max(0, Duration.between(started, now).toSeconds()));
        }
        return new FridgeSummary(fridge, rs.getTimestamp("created_at").toInstant(),
                FridgeStatus.valueOf(rs.getString("status")), rs.getBoolean("silent"), last, open);
    }
}
