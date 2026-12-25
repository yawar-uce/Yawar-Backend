package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.delivery.DeliveryLog;
import ec.yawar.notifications.application.delivery.DeliveryStatus;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Kind;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcDeliveryLog implements DeliveryLog {

    private final JdbcClient jdbc;

    JdbcDeliveryLog(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Page<Row> page(Filter filter, int page, int size) {
        Map<String, Object> values = new HashMap<>();
        StringBuilder where = new StringBuilder(" FROM delivery WHERE true");
        and(where, values, "status = :status", "status", filter.status() == null ? null : filter.status().name());
        and(where, values, "channel = :channel", "channel", filter.channel() == null ? null : filter.channel().name());
        and(where, values, "donor_id = :donor AND kind <> '" + Kind.CAMPAIGN_INVITATION + "'", "donor",
                filter.donorId());
        and(where, values, "created_at >= :from", "from", utc(filter.from()));
        and(where, values, "created_at < :before", "before", utc(filter.before()));
        long total = jdbc.sql("SELECT count(*)" + where).params(values).query(Long.class).single();
        return new Page<>(jdbc.sql("SELECT *" + where + " ORDER BY created_at DESC, id LIMIT :size OFFSET :offset")
                .params(values).param("size", size).param("offset", (long) page * size)
                .query(JdbcDeliveryLog::row).list(), page, size, total);
    }

    /** The condition is a constant of this class; what the caller sent only travels as a parameter. */
    private static void and(StringBuilder where, Map<String, Object> values, String condition, String name,
            Object value) {
        if (value != null) {
            where.append(" AND ").append(condition);
            values.put(name, value);
        }
    }

    /**
     * A campaign asks for one blood type, so who was invited, and when, would tell the type of a donor to who reads
     * this log: an invitation is listed without its donor, and is not found by donor.
     */
    private static Row row(ResultSet rs, int number) throws SQLException {
        Kind kind = Kind.valueOf(rs.getString("kind"));
        return new Row(rs.getObject("id", UUID.class), rs.getObject("notification_id", UUID.class),
                kind == Kind.CAMPAIGN_INVITATION ? null : rs.getObject("donor_id", UUID.class), kind,
                Channel.valueOf(rs.getString("channel")), DeliveryStatus.valueOf(rs.getString("status")),
                rs.getInt("attempts"), rs.getString("error_code"), instant(rs, "created_at"),
                instant(rs, "next_attempt_at"), instant(rs, "sent_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
