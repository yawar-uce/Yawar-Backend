package ec.yawar.coldchain.infrastructure.persistence;

import ec.yawar.coldchain.application.ReadingQueries;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Reads of the hypertable and of the continuous aggregate. Both filter on the sensor and a half-open time range, which
 * the primary key {@code (sensor_id, ts)} and the chunk exclusion serve; the page is offset-based inside a window that
 * the use case has already bounded.
 */
@Repository
class JdbcReadingQueries implements ReadingQueries {

    private final JdbcClient jdbc;

    JdbcReadingQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public RawPage raw(UUID fridgeId, Instant from, Instant to, int page, int size) {
        long total = jdbc.sql("SELECT count(*) FROM reading WHERE sensor_id = :id AND ts >= :from AND ts < :to")
                .param("id", fridgeId).param("from", Timestamp.from(from)).param("to", Timestamp.from(to))
                .query(Long.class).single();
        List<ReadingPoint> items = jdbc.sql("""
                SELECT ts, temperature FROM reading
                WHERE sensor_id = :id AND ts >= :from AND ts < :to
                ORDER BY ts LIMIT :size OFFSET :offset
                """).param("id", fridgeId).param("from", Timestamp.from(from)).param("to", Timestamp.from(to))
                .param("size", size).param("offset", (long) page * size)
                .query((rs, n) -> new ReadingPoint(rs.getTimestamp("ts").toInstant(), rs.getDouble("temperature")))
                .list();
        return new RawPage(items, page, size, total);
    }

    @Override
    public BucketPage fiveMinute(UUID fridgeId, Instant from, Instant to, int page, int size) {
        long total = jdbc.sql("SELECT count(*) FROM reading_5min WHERE sensor_id = :id AND bucket >= :from "
                + "AND bucket < :to").param("id", fridgeId).param("from", Timestamp.from(from))
                .param("to", Timestamp.from(to)).query(Long.class).single();
        List<BucketPoint> items = jdbc.sql("""
                SELECT bucket, min_temperature, max_temperature, avg_temperature FROM reading_5min
                WHERE sensor_id = :id AND bucket >= :from AND bucket < :to
                ORDER BY bucket LIMIT :size OFFSET :offset
                """).param("id", fridgeId).param("from", Timestamp.from(from)).param("to", Timestamp.from(to))
                .param("size", size).param("offset", (long) page * size)
                .query((rs, n) -> new BucketPoint(rs.getTimestamp("bucket").toInstant(),
                        rs.getDouble("min_temperature"), rs.getDouble("max_temperature"),
                        rs.getDouble("avg_temperature"))).list();
        return new BucketPage(items, page, size, total);
    }
}
