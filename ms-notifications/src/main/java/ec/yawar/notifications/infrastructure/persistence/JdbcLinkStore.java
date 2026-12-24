package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.telegram.LinkStore;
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
class JdbcLinkStore implements LinkStore {

    private final JdbcClient jdbc;

    JdbcLinkStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public List<Instant> createdSince(UUID donorId, Instant since) {
        // What is older does not count any more, so this is also where it is cleaned up.
        jdbc.sql("DELETE FROM telegram_link WHERE donor_id = :donor AND created_at <= :since")
                .param("donor", donorId).param("since", utc(since)).update();
        return jdbc.sql("SELECT created_at FROM telegram_link WHERE donor_id = :donor ORDER BY created_at")
                .param("donor", donorId)
                .query((rs, n) -> rs.getObject(1, OffsetDateTime.class).toInstant()).list();
    }

    @Override
    public void close(UUID donorId, Instant now) {
        jdbc.sql("UPDATE telegram_link SET closed_at = :now WHERE donor_id = :donor AND closed_at IS NULL")
                .param("donor", donorId).param("now", utc(now)).update();
    }

    @Override
    public void add(String codeHash, UUID donorId, Instant now, Instant expiresAt) {
        jdbc.sql("INSERT INTO telegram_link (code_hash, donor_id, created_at, expires_at) "
                        + "VALUES (:hash, :donor, :now, :expires)")
                .param("hash", codeHash).param("donor", donorId).param("now", utc(now))
                .param("expires", utc(expiresAt)).update();
    }

    @Override
    public Optional<UUID> use(String codeHash, Instant now) {
        return jdbc.sql("UPDATE telegram_link SET closed_at = :now WHERE code_hash = :hash AND closed_at IS NULL "
                        + "AND expires_at > :now RETURNING donor_id")
                .param("hash", codeHash).param("now", utc(now)).query(UUID.class).optional();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("DELETE FROM telegram_link WHERE donor_id = :donor").param("donor", donorId).update();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
