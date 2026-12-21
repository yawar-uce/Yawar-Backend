package ec.yawar.distribution.infrastructure.persistence;

import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
import ec.yawar.distribution.domain.SagaStep;
import ec.yawar.distribution.domain.StatusReason;
import ec.yawar.distribution.domain.UnitsOrder;
import jakarta.persistence.CollectionTable;
import jakarta.persistence.Column;
import jakarta.persistence.ElementCollection;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.OrderBy;
import jakarta.persistence.Table;
import jakarta.persistence.Version;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Row of {@code distribution_request}; state is copied in and out of the domain {@link DistributionRequest}. Rows are
 * created by the insert of {@link JpaRequestRepository}, which also writes the idempotency key.
 */
@Entity
@Table(name = "distribution_request")
class RequestEntity {

    @Id
    private UUID id;

    @Column(name = "hospital_code", nullable = false, updatable = false, length = 64)
    private String hospitalCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "blood_type", nullable = false, updatable = false, length = 10)
    private BloodType bloodType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 20)
    private Component component;

    @Column(nullable = false, updatable = false)
    private int quantity;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, updatable = false, length = 10)
    private Priority priority;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private RequestStatus status;

    @Enumerated(EnumType.STRING)
    @Column(name = "status_reason", length = 40)
    private StatusReason statusReason;

    @Enumerated(EnumType.STRING)
    @Column(name = "pending_step", length = 10)
    private SagaStep pendingStep;

    @Column(name = "step_message_id")
    private UUID stepMessageId;

    @Column(name = "step_actor", length = 64)
    private String stepActor;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "expiries_in_a_row", nullable = false)
    private int expiriesInARow;

    @Column(name = "reservation_id")
    private UUID reservationId;

    @Column(name = "reserved_until")
    private Instant reservedUntil;

    @ElementCollection
    @CollectionTable(name = "request_unit", joinColumns = @JoinColumn(name = "request_id"))
    @OrderBy("expiresAt, unitId")
    private List<RequestUnitRow> units = new ArrayList<>();

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Version
    private long version;

    protected RequestEntity() {
        // JPA
    }

    void apply(DistributionRequest.Snapshot s) {
        this.status = s.status();
        this.statusReason = s.statusReason();
        this.pendingStep = s.pendingStep();
        this.stepMessageId = s.stepMessageId();
        this.stepActor = s.stepActor();
        this.attempts = s.attempts();
        this.expiriesInARow = s.expiriesInARow();
        this.reservationId = s.reservationId();
        this.reservedUntil = s.reservedUntil();
        this.updatedAt = s.updatedAt();
        List<RequestUnitRow> rows = s.units().stream().map(RequestUnitRow::from).toList();
        if (!rows.equals(List.copyOf(this.units))) {
            this.units.clear();
            this.units.addAll(rows);
        }
    }

    DistributionRequest toDomain() {
        return DistributionRequest.restore(new DistributionRequest.Snapshot(id, new HospitalCode(hospitalCode),
                new UnitsOrder(bloodType, component, quantity, priority), status, statusReason, pendingStep,
                stepMessageId, stepActor, attempts, expiriesInARow, reservationId, reservedUntil,
                units.stream().map(RequestUnitRow::toDomain).toList(), createdAt, updatedAt, version));
    }

    long getVersion() {
        return version;
    }
}
