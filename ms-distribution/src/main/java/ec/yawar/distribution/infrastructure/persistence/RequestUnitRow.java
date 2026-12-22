package ec.yawar.distribution.infrastructure.persistence;

import ec.yawar.distribution.domain.ReservedUnit;
import jakarta.persistence.Column;
import jakarta.persistence.Embeddable;
import java.time.Instant;
import java.util.UUID;

/** Row of {@code request_unit}, owned by its request. */
@Embeddable
record RequestUnitRow(
        @Column(name = "unit_id", nullable = false) UUID unitId,
        @Column(name = "bank_id", nullable = false) UUID bankId,
        @Column(name = "expires_at", nullable = false) Instant expiresAt) {

    static RequestUnitRow from(ReservedUnit unit) {
        return new RequestUnitRow(unit.unitId(), unit.bankId(), unit.expiresAt());
    }

    ReservedUnit toDomain() {
        return new ReservedUnit(unitId, bankId, expiresAt);
    }
}
