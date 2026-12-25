package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.contact.OptOutStore;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcOptOutStore implements OptOutStore {

    private final JdbcClient jdbc;

    JdbcOptOutStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean optedOut(UUID donorId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM campaign_opt_out WHERE donor_id = :donor)")
                .param("donor", donorId).query(Boolean.class).single();
    }

    @Override
    public boolean optOut(UUID donorId, Instant now) {
        return jdbc.sql("INSERT INTO campaign_opt_out (donor_id, since) VALUES (:donor, :now) "
                        + "ON CONFLICT (donor_id) DO NOTHING")
                .param("donor", donorId).param("now", now.atOffset(ZoneOffset.UTC)).update() == 1;
    }

    @Override
    public boolean optIn(UUID donorId) {
        return delete(donorId);
    }

    @Override
    public void erase(UUID donorId) {
        delete(donorId);
    }

    private boolean delete(UUID donorId) {
        return jdbc.sql("DELETE FROM campaign_opt_out WHERE donor_id = :donor").param("donor", donorId).update() == 1;
    }
}
