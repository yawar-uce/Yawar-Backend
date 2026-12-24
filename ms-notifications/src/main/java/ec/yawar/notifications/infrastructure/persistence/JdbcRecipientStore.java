package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.recipient.RecipientStore;
import ec.yawar.notifications.domain.recipient.Recipient;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcRecipientStore implements RecipientStore {

    private final JdbcClient jdbc;

    JdbcRecipientStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Recipient lock(UUID donorId) {
        insertIfAbsent(Recipient.unknown(donorId));
        return jdbc.sql("SELECT * FROM recipient WHERE donor_id = :donor FOR UPDATE").param("donor", donorId)
                .query(JdbcRecipientStore::recipient).single();
    }

    @Override
    public Recipient find(UUID donorId) {
        return jdbc.sql("SELECT * FROM recipient WHERE donor_id = :donor").param("donor", donorId)
                .query(JdbcRecipientStore::recipient).optional().orElseGet(() -> Recipient.unknown(donorId));
    }

    @Override
    public Optional<Recipient> findByUser(String userId) {
        return jdbc.sql("SELECT * FROM recipient WHERE user_id = :user").param("user", userId)
                .query(JdbcRecipientStore::recipient).optional();
    }

    @Override
    public Optional<Recipient> lockByUser(String userId) {
        return jdbc.sql("SELECT * FROM recipient WHERE user_id = :user FOR UPDATE").param("user", userId)
                .query(JdbcRecipientStore::recipient).optional();
    }

    @Override
    public void save(Recipient r) {
        if (r.userId() != null) {
            jdbc.sql("UPDATE recipient SET user_id = NULL WHERE user_id = :user AND donor_id <> :donor")
                    .param("user", r.userId()).param("donor", r.donorId()).update();
        }
        jdbc.sql("""
                UPDATE recipient SET user_id = :user, communications = :communications, consent_version = :consentVersion,
                    eligible = :eligible, eligibility_version = :eligibilityVersion, erased = :erased, updated_at = now()
                WHERE donor_id = :donor""")
                .param("user", r.userId()).param("communications", r.communications())
                .param("consentVersion", r.consentVersion()).param("eligible", r.eligible())
                .param("eligibilityVersion", r.eligibilityVersion()).param("erased", r.erased())
                .param("donor", r.donorId()).update();
    }

    private void insertIfAbsent(Recipient r) {
        jdbc.sql("""
                INSERT INTO recipient (donor_id, communications, consent_version, eligibility_version, erased)
                VALUES (:donor, false, :version, :version, false) ON CONFLICT (donor_id) DO NOTHING""")
                .param("donor", r.donorId()).param("version", r.consentVersion()).update();
    }

    private static Recipient recipient(ResultSet rs, int row) throws SQLException {
        return new Recipient(rs.getObject("donor_id", UUID.class), rs.getString("user_id"),
                rs.getBoolean("communications"), rs.getLong("consent_version"),
                rs.getObject("eligible", Boolean.class), rs.getLong("eligibility_version"), rs.getBoolean("erased"));
    }
}
