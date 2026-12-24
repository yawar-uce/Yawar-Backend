package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.Page;
import ec.yawar.notifications.application.request.ContactRequest;
import ec.yawar.notifications.application.request.ContactRequest.Status;
import ec.yawar.notifications.application.request.ContactRequestStore;
import java.sql.ResultSet;
import java.sql.SQLException;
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
class JdbcContactRequestStore implements ContactRequestStore {

    /** A Telegram that failed may still go out by email, so what is pending or sent counts before what failed. */
    private static final String REQUEST = """
            SELECT r.*, (SELECT CASE WHEN count(*) = 0 THEN 'IN_APP_ONLY' WHEN bool_or(d.status = 'SENT') THEN 'SENT'
                                     WHEN bool_or(d.status = 'PENDING') THEN 'PENDING' ELSE 'FAILED' END
                           FROM delivery d WHERE d.source = 'contact-request:' || r.id) AS status
              FROM contact_request r
            """;

    private final JdbcClient jdbc;

    JdbcContactRequestStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<ContactRequest> find(String requestedBy, String key) {
        return jdbc.sql(REQUEST + "WHERE r.requested_by = :by AND r.idempotency_key = :key").param("by", requestedBy)
                .param("key", key).query(JdbcContactRequestStore::request).optional();
    }

    @Override
    public boolean add(UUID id, UUID donorId, String requestedBy, String key, Instant now) {
        return jdbc.sql("""
                INSERT INTO contact_request (id, donor_id, requested_by, idempotency_key, requested_at)
                VALUES (:id, :donor, :by, :key, :now) ON CONFLICT ON CONSTRAINT uq_contact_request_key DO NOTHING""")
                .param("id", id).param("donor", donorId).param("by", requestedBy).param("key", key)
                .param("now", now.atOffset(ZoneOffset.UTC)).update() == 1;
    }

    @Override
    public Page<ContactRequest> page(UUID donorId, int page, int size) {
        long total = jdbc.sql("SELECT count(*) FROM contact_request WHERE donor_id = :donor").param("donor", donorId)
                .query(Long.class).single();
        return new Page<>(jdbc.sql(REQUEST + "WHERE r.donor_id = :donor ORDER BY r.requested_at DESC, r.id "
                        + "LIMIT :size OFFSET :offset").param("donor", donorId).param("size", size)
                .param("offset", (long) page * size).query(JdbcContactRequestStore::request).list(), page, size, total);
    }

    private static ContactRequest request(ResultSet rs, int row) throws SQLException {
        return new ContactRequest(rs.getObject("id", UUID.class), rs.getObject("donor_id", UUID.class),
                rs.getString("requested_by"), rs.getObject("requested_at", OffsetDateTime.class).toInstant(),
                Status.valueOf(rs.getString("status")));
    }
}
