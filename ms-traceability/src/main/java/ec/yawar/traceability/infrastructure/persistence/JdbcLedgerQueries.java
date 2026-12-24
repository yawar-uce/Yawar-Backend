package ec.yawar.traceability.infrastructure.persistence;

import ec.yawar.traceability.application.query.LedgerQueries;
import ec.yawar.traceability.application.query.Page;
import ec.yawar.traceability.domain.ledger.DomainEvent;
import ec.yawar.traceability.domain.ledger.LedgerEntry;
import ec.yawar.traceability.domain.ledger.LedgerHead;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

/** {@link LedgerQueries} with plain SQL. Only the fixed condition of each filter that is present is concatenated. */
@Repository
@Transactional(readOnly = true)
class JdbcLedgerQueries implements LedgerQueries {

    private final JdbcClient jdbc;

    JdbcLedgerQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Page<LedgerEntry> list(Filter filter, int page, int size) {
        Map<String, Object> params = new HashMap<>();
        String where = where(filter, params);
        long total = jdbc.sql("SELECT count(*)" + where).params(params).query(Long.class).single();
        params.put("limit", size);
        params.put("offset", (long) page * size);
        return new Page<>(jdbc.sql("SELECT *" + where + " ORDER BY position DESC LIMIT :limit OFFSET :offset")
                .params(params).query(JdbcLedgerQueries::entry).list(), page, size, total);
    }

    @Override
    public List<LedgerEntry> next(Filter filter, LedgerEntry previous, int limit) {
        Map<String, Object> params = new HashMap<>();
        String where = where(filter, params);
        if (previous != null) {
            where += " AND (occurred_at, position) > (:occurred, :position)";
            params.put("occurred", utc(previous.event().occurredAt()));
            params.put("position", previous.position());
        }
        params.put("limit", limit);
        return jdbc.sql("SELECT *" + where + " ORDER BY occurred_at, position LIMIT :limit")
                .params(params).query(JdbcLedgerQueries::entry).list();
    }

    @Override
    public LedgerHead head() {
        return jdbc.sql("SELECT position, hash FROM ledger_head").query(JdbcLedgerQueries::link).single();
    }

    @Override
    public Optional<LedgerHead> at(long position) {
        return jdbc.sql("SELECT position, hash FROM event_ledger WHERE position = :position")
                .param("position", position).query(JdbcLedgerQueries::link).optional();
    }

    @Override
    public List<LedgerEntry> rowsAfter(long position, int limit) {
        return jdbc.sql("SELECT * FROM event_ledger WHERE position > :position ORDER BY position LIMIT :limit")
                .param("position", position).param("limit", limit).query(JdbcLedgerQueries::entry).list();
    }

    private static String where(Filter filter, Map<String, Object> params) {
        StringBuilder where = new StringBuilder(" FROM event_ledger WHERE true");
        if (filter.eventType() != null) {
            where.append(" AND event_type = :type");
            params.put("type", filter.eventType());
        }
        if (filter.aggregateId() != null) {
            where.append(" AND aggregate_id = :aggregate");
            params.put("aggregate", filter.aggregateId());
        }
        if (filter.from() != null) {
            where.append(" AND occurred_at >= :from");
            params.put("from", utc(filter.from()));
        }
        if (filter.before() != null) {
            where.append(" AND occurred_at < :before");
            params.put("before", utc(filter.before()));
        }
        return where.toString();
    }

    private static LedgerHead link(ResultSet rs, int row) throws SQLException {
        return new LedgerHead(rs.getLong("position"), rs.getString("hash"));
    }

    private static LedgerEntry entry(ResultSet rs, int row) throws SQLException {
        return new LedgerEntry(rs.getLong("position"), new DomainEvent(rs.getObject("event_id", UUID.class),
                rs.getString("event_type"), rs.getString("aggregate_id"), rs.getLong("aggregate_version"),
                rs.getObject("occurred_at", OffsetDateTime.class).toInstant(), rs.getString("producer"),
                rs.getString("correlation_id"), rs.getString("payload")),
                rs.getObject("recorded_at", OffsetDateTime.class).toInstant(), rs.getString("previous_hash"),
                rs.getString("hash"));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
