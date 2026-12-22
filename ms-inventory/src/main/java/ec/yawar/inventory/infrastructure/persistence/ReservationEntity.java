package ec.yawar.inventory.infrastructure.persistence;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.Reservation;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.UUID;

/** Row of {@code reservation}; state is copied in and out of the domain {@link Reservation}. */
@Entity
@Table(name = "reservation")
class ReservationEntity {

    @Id
    private UUID id;

    @Column(name = "request_id", updatable = false)
    private UUID requestId;

    @Column(name = "bank_id", updatable = false)
    private UUID bankId;

    @Enumerated(EnumType.STRING)
    @Column(name = "blood_type", updatable = false, length = 10)
    private BloodType bloodType;

    @Enumerated(EnumType.STRING)
    @Column(updatable = false, length = 20)
    private Component component;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private Reservation.Status status;

    @Enumerated(EnumType.STRING)
    @Column(name = "rejection_reason", length = 40)
    private Reservation.RejectionReason rejectionReason;

    @Column(name = "expires_at")
    private Instant expiresAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected ReservationEntity() {
        // JPA
    }

    static ReservationEntity from(Reservation reservation, Instant now) {
        ReservationEntity entity = new ReservationEntity();
        entity.id = reservation.id();
        entity.requestId = reservation.requestId();
        entity.bankId = reservation.bankId();
        entity.bloodType = reservation.bloodType();
        entity.component = reservation.component();
        entity.quantity = reservation.quantity();
        entity.apply(reservation, now);
        return entity;
    }

    void apply(Reservation reservation, Instant now) {
        this.status = reservation.status();
        this.rejectionReason = reservation.rejectionReason();
        this.expiresAt = reservation.expiresAt();
        this.updatedAt = now;
    }

    Reservation toDomain() {
        return new Reservation(id, requestId, bankId, bloodType, component, quantity, status, rejectionReason,
                expiresAt, version);
    }

    long getVersion() {
        return version;
    }
}
