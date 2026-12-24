package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.request.RetainedContactStore;
import ec.yawar.notifications.application.request.RetentionPolicy;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.contact.Contact;
import ec.yawar.notifications.infrastructure.crypto.ContactCipher;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcRetainedContactStore implements RetainedContactStore {

    private static final String EMAIL = "email";
    private static final String CHAT = "chat";

    private final JdbcClient jdbc;
    /** Null while the retention is off: then nothing is written nor read. */
    private final ContactCipher cipher;

    JdbcRetainedContactStore(JdbcClient jdbc, RetentionPolicy policy,
            @Value("${yawar.notifications.lookback.key}") String key,
            @Value("${yawar.notifications.contact.key}") String contactKey) {
        this.jdbc = jdbc;
        this.cipher = policy.enabled() ? ContactCipher.lookback(key, contactKey) : null;
    }

    @Override
    public void keep(Contact c, Instant expiresAt) {
        jdbc.sql("""
                INSERT INTO retained_contact (donor_id, email, chat_id, expires_at)
                VALUES (:donor, :email, :chat, :expires) ON CONFLICT (donor_id) DO NOTHING""")
                .param("donor", c.donorId()).param("email", seal(c.donorId(), EMAIL, c.email()))
                .param("chat", seal(c.donorId(), CHAT, c.chatId())).param("expires", expiresAt.atOffset(ZoneOffset.UTC))
                .update();
    }

    @Override
    public Optional<Contact> find(UUID donorId, Instant now) {
        return jdbc.sql("SELECT email, chat_id FROM retained_contact WHERE donor_id = :donor AND expires_at > :now")
                .param("donor", donorId).param("now", now.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> {
                    String chat = open(donorId, CHAT, rs.getBytes("chat_id"));
                    return new Contact(donorId, chat == null ? Channel.EMAIL : Channel.TELEGRAM,
                            open(donorId, EMAIL, rs.getBytes(EMAIL)), chat, null, 0);
                }).optional();
    }

    @Override
    public void used(UUID requestId, UUID donorId, String usedBy, Instant now) {
        jdbc.sql("INSERT INTO retained_contact_use (request_id, donor_id, used_by, used_at) "
                        + "VALUES (:request, :donor, :by, :now)").param("request", requestId).param("donor", donorId)
                .param("by", usedBy).param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void deleteExpired(Instant now) {
        jdbc.sql("DELETE FROM retained_contact WHERE expires_at <= :now")
                .param("now", now.atOffset(ZoneOffset.UTC)).update();
    }

    @Override
    public void deleteAll() {
        jdbc.sql("DELETE FROM retained_contact").update();
    }

    private byte[] seal(UUID donorId, String field, String text) {
        return text == null ? null : cipher.seal(donorId, field, text);
    }

    private String open(UUID donorId, String field, byte[] sealed) {
        return sealed == null ? null : cipher.open(donorId, field, sealed);
    }
}
