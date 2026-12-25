package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.delivery.Delivery;
import ec.yawar.notifications.application.delivery.DeliveryStore;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Kind;
import ec.yawar.notifications.domain.message.Message;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcDeliveryStore implements DeliveryStore {

    /** The order in which the pending ones are taken: what is due first, and among those the oldest. */
    private static final int FIRST = 0;
    private static final int LAST = 1;

    private final JdbcClient jdbc;

    JdbcDeliveryStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(String source, UUID notificationId, UUID donorId, Kind kind, Channel channel,
            Instant expiresAt, Instant now) {
        jdbc.sql("""
                INSERT INTO delivery (id, source, notification_id, donor_id, kind, channel, priority, expires_at,
                                      next_attempt_at, created_at)
                VALUES (:id, :source, :notification, :donor, :kind, :channel, :priority, :expires, :now, :now)
                ON CONFLICT ON CONSTRAINT uq_delivery DO NOTHING""")
                .param("id", UUID.randomUUID()).param("source", source).param("notification", notificationId)
                .param("donor", donorId).param("kind", kind.name()).param("channel", channel.name())
                .param("priority", kind.goesLast() ? LAST : FIRST)
                .param("expires", expiresAt == null ? null : utc(expiresAt), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("now", utc(now)).update();
    }

    @Override
    public Optional<Delivery> take(Channel channel, Instant now, Instant until) {
        return jdbc.sql("""
                WITH due AS MATERIALIZED (
                    SELECT id FROM delivery
                     WHERE status = 'PENDING' AND channel = :channel AND next_attempt_at <= :now
                     ORDER BY priority, next_attempt_at, id LIMIT 1 FOR UPDATE SKIP LOCKED)
                UPDATE delivery d SET next_attempt_at = :until
                  FROM due, notification n
                 WHERE d.id = due.id AND n.id = d.notification_id
                RETURNING d.*, n.title, n.body, n.link""")
                .param("until", utc(until)).param("channel", channel.name()).param("now", utc(now))
                .query(JdbcDeliveryStore::delivery).optional();
    }

    @Override
    public boolean sent(UUID id, Instant now) {
        return jdbc.sql("UPDATE delivery SET status = 'SENT', attempts = attempts + 1, sent_at = :now, "
                        + "next_attempt_at = NULL, error_code = NULL WHERE id = :id AND status = 'PENDING'")
                .param("id", id).param("now", utc(now)).update() == 1;
    }

    @Override
    public boolean failed(UUID id, int attempts, String error) {
        return jdbc.sql("UPDATE delivery SET status = 'FAILED', attempts = :attempts, error_code = :error, "
                        + "next_attempt_at = NULL WHERE id = :id AND status = 'PENDING'")
                .param("id", id).param("attempts", attempts).param("error", error).update() == 1;
    }

    @Override
    public void tryAgain(UUID id, int attempts, String error, Instant at) {
        jdbc.sql("UPDATE delivery SET attempts = :attempts, error_code = COALESCE(:error, error_code), "
                        + "next_attempt_at = :at WHERE id = :id AND status = 'PENDING'")
                .param("id", id).param("attempts", attempts).param("error", error).param("at", utc(at)).update();
    }

    @Override
    public void cancel(UUID id) {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL "
                + "WHERE id = :id AND status = 'PENDING'").param("id", id).update();
    }

    @Override
    public void cancelBySource(UUID donorId, String source) {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL "
                        + "WHERE donor_id = :donor AND source = :source AND status = 'PENDING'")
                .param("donor", donorId).param("source", source).update();
    }

    @Override
    public List<String> pendingSources(UUID donorId, Kind kind) {
        return jdbc.sql("SELECT DISTINCT source FROM delivery WHERE donor_id = :donor AND kind = :kind "
                        + "AND status = 'PENDING'")
                .param("donor", donorId).param("kind", kind.name()).query(String.class).list();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("UPDATE delivery SET status = CASE status WHEN 'PENDING' THEN 'CANCELLED' ELSE status END, "
                        + "next_attempt_at = NULL, donor_id = NULL WHERE donor_id = :donor")
                .param("donor", donorId).update();
    }

    private static Delivery delivery(ResultSet rs, int row) throws SQLException {
        OffsetDateTime expiresAt = rs.getObject("expires_at", OffsetDateTime.class);
        return new Delivery(rs.getObject("id", UUID.class), rs.getString("source"),
                rs.getObject("notification_id", UUID.class), rs.getObject("donor_id", UUID.class),
                Channel.valueOf(rs.getString("channel")), rs.getInt("attempts"),
                expiresAt == null ? null : expiresAt.toInstant(),
                new Message(Kind.valueOf(rs.getString("kind")), rs.getString("title"), rs.getString("body"),
                        rs.getString("link")));
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
