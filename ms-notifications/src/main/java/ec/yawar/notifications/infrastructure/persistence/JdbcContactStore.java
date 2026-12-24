package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.infrastructure.crypto.ContactCipher;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcContactStore implements ContactStore {

    private static final String EMAIL = "email";
    private static final String CHAT = "chat";

    private final JdbcClient jdbc;
    private final ContactCipher cipher;

    JdbcContactStore(JdbcClient jdbc, ContactCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public Contact find(UUID donorId) {
        return jdbc.sql("SELECT * FROM contact WHERE donor_id = :donor").param("donor", donorId)
                .query(this::contact).optional().orElseGet(() -> Contact.none(donorId));
    }

    @Override
    public Contact save(Contact c) {
        return jdbc.sql("""
                INSERT INTO contact (donor_id, channel, email, chat_id, linked_at, version)
                VALUES (:donor, :channel, :email, :chat, :linkedAt, :version + 1)
                ON CONFLICT (donor_id) DO UPDATE SET channel = excluded.channel, email = excluded.email,
                    chat_id = excluded.chat_id, linked_at = excluded.linked_at, version = contact.version + 1
                RETURNING *""")
                .param("donor", c.donorId()).param("channel", c.channel().name())
                .param("email", seal(c.donorId(), EMAIL, c.email())).param("chat", seal(c.donorId(), CHAT, c.chatId()))
                .param("linkedAt", c.linkedAt() == null ? null : c.linkedAt().atOffset(ZoneOffset.UTC))
                .param("version", c.version()).query(this::contact).single();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("DELETE FROM contact WHERE donor_id = :donor").param("donor", donorId).update();
    }

    private byte[] seal(UUID donorId, String field, String text) {
        return text == null ? null : cipher.seal(donorId, field, text);
    }

    private Contact contact(ResultSet rs, int row) throws SQLException {
        UUID donor = rs.getObject("donor_id", UUID.class);
        byte[] email = rs.getBytes("email");
        byte[] chat = rs.getBytes("chat_id");
        OffsetDateTime linkedAt = rs.getObject("linked_at", OffsetDateTime.class);
        return new Contact(donor, Channel.valueOf(rs.getString("channel")),
                email == null ? null : cipher.open(donor, EMAIL, email),
                chat == null ? null : cipher.open(donor, CHAT, chat),
                linkedAt == null ? null : linkedAt.toInstant(), rs.getLong("version"));
    }
}
