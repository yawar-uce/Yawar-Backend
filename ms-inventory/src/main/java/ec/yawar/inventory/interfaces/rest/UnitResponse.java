package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.UnitStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.UUID;

/**
 * A blood unit as staff see it. The donor is deliberately absent: a unit's blood type next to a donor id would be
 * health data of a person (LOPDP); {@code donationId} is the traceability link.
 */
@Schema(name = "Unit")
record UnitResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID id,
        @Schema(description = "Donation the unit comes from (an id of ms-appointments)",
                requiredMode = RequiredMode.REQUIRED) UUID donationId,
        @Schema(description = "Site that holds the unit (the donation point id)",
                requiredMode = RequiredMode.REQUIRED) UUID bankId,
        @Schema(description = "Null until logistics confirm it when releasing the unit", nullable = true)
        BloodType bloodType,
        @Schema(requiredMode = RequiredMode.REQUIRED) Component component,
        @Schema(requiredMode = RequiredMode.REQUIRED) UnitStatus status,
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant collectedAt,
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant expiresAt,
        @Schema(description = "True when expiresAt has passed", requiredMode = RequiredMode.REQUIRED)
        boolean expired,
        @Schema(description = "Fridge that keeps the unit (an id of ms-cold-chain)", nullable = true) UUID fridgeId,
        @Schema(description = "Reservation that holds the unit while RESERVED, IN_TRANSIT or DELIVERED",
                nullable = true) UUID reservationId,
        @Schema(description = "Only when DISCARDED", nullable = true) DiscardReason discardReason,
        @Schema(description = "Only when DISCARDED: optional note of the staff member", nullable = true)
        String discardNote,
        @Schema(description = "Version; the ETag of the unit is \"<version>\"", requiredMode = RequiredMode.REQUIRED)
        long version) {

    static UnitResponse from(BloodUnit u, Instant now) {
        return new UnitResponse(u.id(), u.donationId(), u.bankId(), u.bloodType(), u.component(), u.status(),
                u.collectedAt(), u.expiresAt(), u.isExpired(now), u.fridgeId(), u.reservationId(), u.discardReason(),
                u.discardNote(), u.version());
    }
}
