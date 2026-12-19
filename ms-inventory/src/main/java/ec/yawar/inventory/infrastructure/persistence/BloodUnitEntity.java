package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.UnitStatus;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/**
 * Row of {@code blood_unit}. JPA stays in this package: the domain {@link BloodUnit} knows nothing of it, and this
 * class only copies state in and out. {@code @Version} is the optimistic lock: Hibernate adds
 * {@code AND version = ?} to every UPDATE and increments it, so a row changed by somebody else fails the flush.
 */
@Entity
@Table(name = "blood_unit")
class BloodUnitEntity {

    @Id
    private UUID id;

    @Column(name = "donation_id", nullable = false, updatable = false)
    private UUID donationId;

    @Column(name = "donor_id", nullable = false, updatable = false)
    private UUID donorId;

    @Enumerated(EnumType.STRING)
    @Column(name = "blood_type", length = 10)
    private BloodType bloodType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private Component component;

    @Column(name = "collected_at", nullable = false, updatable = false)
    private Instant collectedAt;

    @Column(name = "expires_at", nullable = false, updatable = false)
    private Instant expiresAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private UnitStatus status;

    @Column(name = "bank_id", nullable = false, updatable = false)
    private UUID bankId;

    @Column(name = "fridge_id")
    private UUID fridgeId;

    @Column(name = "reservation_id")
    private UUID reservationId;

    @Enumerated(EnumType.STRING)
    @Column(name = "discard_reason", length = 30)
    private DiscardReason discardReason;

    @Column(name = "discard_note", length = 200)
    private String discardNote;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected BloodUnitEntity() {
        // JPA
    }

    static BloodUnitEntity from(BloodUnit unit, Instant now) {
        BloodUnitEntity entity = new BloodUnitEntity();
        entity.id = unit.id();
        entity.donationId = unit.donationId();
        entity.donorId = unit.donorId();
        entity.component = unit.component();
        entity.collectedAt = unit.collectedAt();
        entity.expiresAt = unit.expiresAt();
        entity.bankId = unit.bankId();
        entity.apply(unit, now);
        return entity;
    }

    /** Copies what can change in the life of a unit. */
    void apply(BloodUnit unit, Instant now) {
        this.bloodType = unit.bloodType();
        this.status = unit.status();
        this.fridgeId = unit.fridgeId();
        this.reservationId = unit.reservationId();
        this.discardReason = unit.discardReason();
        this.discardNote = unit.discardNote();
        this.updatedAt = now;
    }

    BloodUnit toDomain() {
        return BloodUnit.restore(id, donationId, donorId, bloodType, component, collectedAt, expiresAt, status, bankId,
                fridgeId, reservationId, discardReason, discardNote, version);
    }

    UUID getId() {
        return id;
    }

    long getVersion() {
        return version;
    }
}
