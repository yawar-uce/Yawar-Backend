package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.message.MessageStore;
import ec.yawar.notifications.domain.message.Audience;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.StockAlert;
import java.time.Instant;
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
class JdbcMessageStore implements MessageStore {

    private final JdbcClient jdbc;

    JdbcMessageStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<UUID> add(String source, List<Audience> audiences, Message message, Instant now) {
        return jdbc.sql("""
                INSERT INTO notification (id, source, kind, audiences, title, body, link, created_at)
                VALUES (:id, :source, :kind, :audiences, :title, :body, :link, :now)
                ON CONFLICT (source) DO NOTHING RETURNING id""")
                .param("id", UUID.randomUUID()).param("source", source).param("kind", message.kind().name())
                .param("audiences", audiences.stream().map(Audience::key).toArray(String[]::new))
                .param("title", message.title()).param("body", message.body()).param("link", message.link())
                .param("now", now.atOffset(ZoneOffset.UTC)).query(UUID.class).optional();
    }

    @Override
    public Optional<UUID> openStockMessage(UUID bankId, Instant since) {
        String prefix = "stock:" + bankId + ":";
        // There may be no row to lock yet, so the lock is on the name.
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:bank, 0))").param("bank", prefix).query().singleRow();
        return jdbc.sql("SELECT id FROM notification WHERE audiences @> ARRAY['role:logistics'] "
                        + "AND kind = 'STOCK_CRITICAL' AND source LIKE :prefix AND created_at > :since "
                        + "ORDER BY created_at DESC LIMIT 1")
                .param("prefix", prefix + "%").param("since", since.atOffset(ZoneOffset.UTC))
                .query(UUID.class).optional();
    }

    @Override
    public List<StockAlert> addStock(UUID message, StockAlert alert) {
        jdbc.sql("""
                INSERT INTO stock_alert (notification_id, blood_type, component, available, minimum)
                VALUES (:message, :type, :component, :available, :minimum)
                ON CONFLICT (notification_id, blood_type, component)
                DO UPDATE SET available = EXCLUDED.available, minimum = EXCLUDED.minimum""")
                .param("message", message).param("type", alert.bloodType()).param("component", alert.component())
                .param("available", alert.available()).param("minimum", alert.minimum()).update();
        return jdbc.sql("SELECT blood_type, component, available, minimum FROM stock_alert "
                        + "WHERE notification_id = :message ORDER BY available, component, blood_type")
                .param("message", message)
                .query((rs, n) -> new StockAlert(rs.getString(1), rs.getString(2), rs.getInt(3), rs.getInt(4))).list();
    }

    @Override
    public boolean hasDonated(UUID donorId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM notification WHERE audiences @> ARRAY[:donor]::text[] "
                        + "AND kind = 'DONATION_THANKS')").param("donor", Audience.donor(donorId).key())
                .query(Boolean.class).single();
    }

    @Override
    public void rewrite(UUID message, Message text) {
        jdbc.sql("UPDATE notification SET title = :title, body = :body WHERE id = :id")
                .param("title", text.title()).param("body", text.body()).param("id", message).update();
        jdbc.sql("DELETE FROM notification_read WHERE notification_id = :id").param("id", message).update();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("DELETE FROM notification WHERE audiences @> ARRAY[:donor]::text[]")
                .param("donor", Audience.donor(donorId).key()).update();
    }
}
