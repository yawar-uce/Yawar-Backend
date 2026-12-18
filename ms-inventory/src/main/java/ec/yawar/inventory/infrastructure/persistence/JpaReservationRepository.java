package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.application.port.out.ReservationRepository;
import ec.yawar.inventory.domain.Reservation;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.OptimisticLockingFailureException;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link ReservationRepository} on JPA, with the same conventions as {@link JpaBloodUnitRepository}: native locking
 * reads, writes flushed at once, everything inside the caller's transaction.
 */
@Repository
class JpaReservationRepository implements ReservationRepository {

    @PersistenceContext
    private EntityManager em;

    private final Clock clock;

    JpaReservationRepository(Clock clock) {
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Reservation insert(Reservation reservation) {
        ReservationEntity entity = ReservationEntity.from(reservation, clock.instant());
        em.persist(entity);
        em.flush();
        return reservation.withVersion(entity.getVersion());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Reservation save(Reservation reservation) {
        ReservationEntity entity = em.find(ReservationEntity.class, reservation.id());
        if (entity == null || entity.getVersion() != reservation.version()) {
            throw new OptimisticLockingFailureException("reservation changed since it was read");
        }
        entity.apply(reservation, clock.instant());
        em.flush();
        return reservation.withVersion(entity.getVersion());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Reservation> findByIdForUpdate(UUID id) {
        return domain(em.createNativeQuery("SELECT * FROM reservation WHERE id = :id FOR UPDATE",
                ReservationEntity.class).setParameter("id", id)).stream().findFirst();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Reservation> lockExpired(Instant now, int limit) {
        return domain(em.createNativeQuery(
                        "SELECT * FROM reservation WHERE status = 'CONFIRMED' AND expires_at <= :now "
                                + "ORDER BY expires_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
                        ReservationEntity.class)
                .setParameter("now", now)
                .setParameter("limit", limit));
    }

    @SuppressWarnings("unchecked")
    private List<Reservation> domain(Query query) {
        List<ReservationEntity> rows = query.getResultList();
        return rows.stream().map(ReservationEntity::toDomain).toList();
    }
}
