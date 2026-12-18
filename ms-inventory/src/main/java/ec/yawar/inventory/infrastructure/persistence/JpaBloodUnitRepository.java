package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import jakarta.persistence.EntityManager;
import jakarta.persistence.PersistenceContext;
import jakarta.persistence.Query;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * {@link BloodUnitRepository} on JPA. Reads that must lock are native queries ({@code FOR UPDATE}, and
 * {@code FOR UPDATE SKIP LOCKED} for the FEFO pick and the expiry sweep): the lock clause and the order are the point
 * of them, so they are written out instead of being left to a query generator. Writes go through the managed entity
 * and are flushed at once, which gives the caller the new {@code @Version} for its event and lets the JDBC queries of
 * the same transaction (stock counts, outbox) see the change.
 *
 * <p>The locking methods need the caller's transaction ({@code MANDATORY}): a lock taken in a transaction of its own
 * would be released before the caller used the rows.
 */
@Repository
class JpaBloodUnitRepository implements BloodUnitRepository {

    private static final String FEFO = """
            SELECT * FROM blood_unit
            WHERE status = 'AVAILABLE' AND blood_type = :bloodType AND component = :component
              AND expires_at > :now %s
            ORDER BY expires_at, id
            LIMIT :quantity
            FOR UPDATE SKIP LOCKED""";

    @PersistenceContext
    private EntityManager em;

    private final Clock clock;

    JpaBloodUnitRepository(Clock clock) {
        this.clock = clock;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public BloodUnit insert(BloodUnit unit) {
        BloodUnitEntity entity = BloodUnitEntity.from(unit, clock.instant());
        em.persist(entity);
        em.flush();
        return unit.withVersion(entity.getVersion());
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public BloodUnit save(BloodUnit unit) {
        BloodUnitEntity entity = em.find(BloodUnitEntity.class, unit.id());
        if (entity == null || entity.getVersion() != unit.version()) {
            throw new StaleUnitVersionException();
        }
        entity.apply(unit, clock.instant());
        em.flush();
        return unit.withVersion(entity.getVersion());
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<BloodUnit> findById(UUID id) {
        return Optional.ofNullable(em.find(BloodUnitEntity.class, id)).map(BloodUnitEntity::toDomain);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<BloodUnit> findByIdForUpdate(UUID id) {
        return domain(em.createNativeQuery("SELECT * FROM blood_unit WHERE id = :id FOR UPDATE",
                BloodUnitEntity.class).setParameter("id", id)).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public boolean existsForDonation(UUID donationId, Component component) {
        return !em.createNativeQuery("SELECT 1 FROM blood_unit WHERE donation_id = :donation AND component = :component")
                .setParameter("donation", donationId).setParameter("component", component.name())
                .getResultList().isEmpty();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<BloodUnit> lockAvailableFefo(BloodType bloodType, Component component, UUID bankId, int quantity,
            Instant now) {
        Query query = em.createNativeQuery(FEFO.formatted(bankId == null ? "" : "AND bank_id = :bank"),
                        BloodUnitEntity.class)
                .setParameter("bloodType", bloodType.name())
                .setParameter("component", component.name())
                .setParameter("now", now)
                .setParameter("quantity", quantity);
        if (bankId != null) {
            query.setParameter("bank", bankId);
        }
        return domain(query);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<BloodUnit> lockByReservation(UUID reservationId) {
        return domain(em.createNativeQuery(
                        "SELECT * FROM blood_unit WHERE reservation_id = :reservation ORDER BY id FOR UPDATE",
                        BloodUnitEntity.class)
                .setParameter("reservation", reservationId));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<BloodUnit> lockInFridge(UUID fridgeId, Set<UnitStatus> statuses) {
        return domain(em.createNativeQuery(
                        "SELECT * FROM blood_unit WHERE fridge_id = :fridge AND status IN (:statuses) "
                                + "ORDER BY id FOR UPDATE", BloodUnitEntity.class)
                .setParameter("fridge", fridgeId)
                .setParameter("statuses", statuses.stream().map(Enum::name).toList()));
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<BloodUnit> lockExpired(Instant now, int limit) {
        return domain(em.createNativeQuery(
                        "SELECT * FROM blood_unit WHERE status IN ('QUARANTINE', 'AVAILABLE') AND expires_at <= :now "
                                + "ORDER BY expires_at, id LIMIT :limit FOR UPDATE SKIP LOCKED",
                        BloodUnitEntity.class)
                .setParameter("now", now)
                .setParameter("limit", limit));
    }

    /**
     * The locked rows as domain objects. Every write of this adapter is flushed at once, so an entity the persistence
     * context already holds is never behind its row when a later query of the same transaction returns it.
     */
    @SuppressWarnings("unchecked")
    private List<BloodUnit> domain(Query query) {
        List<BloodUnitEntity> rows = query.getResultList();
        return rows.stream().map(BloodUnitEntity::toDomain).toList();
    }
}
