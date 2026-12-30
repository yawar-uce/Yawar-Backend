package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.contact.StopCodeStore;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcStopCodeStore implements StopCodeStore {

    private final JdbcClient jdbc;

    JdbcStopCodeStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void add(String codeHash, UUID donorId, Instant expiresAt) {
        jdbc.sql("INSERT INTO campaign_stop_code (code_hash, donor_id, expires_at) VALUES (:hash, :donor, :expires)")
                .param("hash", codeHash).param("donor", donorId).param("expires", utc(expiresAt)).update();
    }

    @Override
    public Optional<UUID> use(String codeHash, Instant now) {
        return jdbc.sql("UPDATE campaign_stop_code SET used_at = :now WHERE code_hash = :hash AND used_at IS NULL "
                        + "AND expires_at > :now RETURNING donor_id")
                .param("hash", codeHash).param("now", utc(now)).query(UUID.class).optional();
    }

    @Override
    public void purge(Instant now) {
        jdbc.sql("DELETE FROM campaign_stop_code WHERE expires_at <= :now").param("now", utc(now)).update();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("DELETE FROM campaign_stop_code WHERE donor_id = :donor").param("donor", donorId).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
