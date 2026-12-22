package ec.yawar.distribution.infrastructure.persistence;

import ec.yawar.distribution.application.port.out.RequestRepository;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.StatusChange;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link RequestRepository} on JPA: native locking reads, writes flushed at once, everything inside the transaction of
 * the caller. The insert and the history are plain SQL on the same connection: {@code ON CONFLICT} is what makes two
 * creates with one key wait for each other, and the history is only ever appended.
 */
@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JpaRequestRepository implements RequestRepository {

    private static final String INSERT = """
            INSERT INTO distribution_request (id, hospital_code, idempotency_key, blood_type, component, quantity,
                                              priority, status, attempts, created_at, updated_at, version)
            VALUES (:id, :hospital, :key, :bloodType, :component, :quantity, :priority, :status, 0, :at, :at, 0)
            ON CONFLICT (hospital_code, idempotency_key) DO NOTHING
            """;
    private static final String INSERT_CHANGE = """
            INSERT INTO request_status_history (request_id, from_status, to_status, reason, actor, changed_at)
            VALUES (:request, :from, :to, :reason, :actor, :at)
            """;

    @PersistenceContext
    private EntityManager em;

    private final JdbcClient jdbc;

    JpaRequestRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public boolean insert(DistributionRequest request, String idempotencyKey) {
        int inserted = jdbc.sql(INSERT)
                .param("id", request.id())
                .param("hospital", request.hospitalCode().value())
                .param("key", idempotencyKey)
                .param("bloodType", request.order().bloodType().name())
                .param("component", request.order().component().name())
                .param("quantity", request.order().quantity())
                .param("priority", request.order().priority().name())
                .param("status", request.status().name())
                .param("at", request.createdAt().atOffset(ZoneOffset.UTC))
                .update();
        if (inserted == 1) {
            appendHistory(request);
        }
        return inserted == 1;
    }

    @Override
    public Optional<DistributionRequest> findByIdempotencyKey(HospitalCode hospital, String idempotencyKey) {
        return first(em.createNativeQuery("SELECT * FROM distribution_request "
                        + "WHERE hospital_code = :hospital AND idempotency_key = :key", RequestEntity.class)
                .setParameter("hospital", hospital.value()).setParameter("key", idempotencyKey));
    }

    @Override
    public void save(DistributionRequest request) {
        RequestEntity entity = em.find(RequestEntity.class, request.id());
        if (entity == null || entity.getVersion() != request.version()) {
            throw new OptimisticLockingFailureException("request changed since it was read");
        }
        entity.apply(request.snapshot());
        em.flush();
        request.storedAs(entity.getVersion());
        appendHistory(request);
    }

    @Override
    public Optional<DistributionRequest> findByIdForUpdate(UUID id) {
        return first(em.createNativeQuery("SELECT * FROM distribution_request WHERE id = :id FOR UPDATE",
                RequestEntity.class).setParameter("id", id));
    }

    @Override
    public Optional<DistributionRequest> findByReservationForUpdate(UUID reservationId) {
        return first(em.createNativeQuery("SELECT * FROM distribution_request WHERE reservation_id = :reservation "
                + "FOR UPDATE", RequestEntity.class).setParameter("reservation", reservationId));
    }

    @Override
    public Optional<DistributionRequest> lockOldestWaiting(Priority priority) {
        return first(em.createNativeQuery("SELECT * FROM distribution_request WHERE status = 'PENDING' "
                        + "AND pending_step IS NULL AND priority = :priority ORDER BY created_at, id LIMIT 1 "
                        + "FOR UPDATE SKIP LOCKED", RequestEntity.class)
                .setParameter("priority", priority.name()));
    }

    /**
     * The clock is the one of the database, the same that wrote {@code published_at}. A published row that the
     * housekeeping of the platform already deleted (7 days) is overdue too.
     */
    @Override
    public List<DistributionRequest> lockOverdue(Duration timeout, int limit) {
        return all(em.createNativeQuery("SELECT r.* FROM distribution_request r "
                        + "LEFT JOIN outbox o ON o.id = r.step_message_id WHERE r.pending_step IS NOT NULL "
                        + "AND (o.id IS NULL OR o.published_at <= now() - make_interval(secs => :seconds)) "
                        + "ORDER BY r.updated_at, r.id LIMIT :limit FOR UPDATE OF r SKIP LOCKED", RequestEntity.class)
                .setParameter("seconds", (double) timeout.toSeconds()).setParameter("limit", limit));
    }

    @Override
    public int countReservationsInFlight() {
        return jdbc.sql("SELECT count(*) FROM distribution_request WHERE pending_step = 'RESERVE'")
                .query(Integer.class).single();
    }

    private void appendHistory(DistributionRequest request) {
        for (StatusChange change : request.pullChanges()) {
            jdbc.sql(INSERT_CHANGE)
                    .param("request", request.id())
                    .param("from", change.from() == null ? null : change.from().name())
                    .param("to", change.to().name())
                    .param("reason", change.reason() == null ? null : change.reason().name())
                    .param("actor", change.actor())
                    .param("at", change.at().atOffset(ZoneOffset.UTC))
                    .update();
        }
    }

    private static Optional<DistributionRequest> first(Query query) {
        return all(query).stream().findFirst();
    }

    private static List<DistributionRequest> all(Query query) {
        List<?> rows = query.getResultList();
        return rows.stream().map(RequestEntity.class::cast).map(RequestEntity::toDomain).toList();
    }
}
