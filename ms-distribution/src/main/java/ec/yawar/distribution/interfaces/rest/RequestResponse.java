package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.DistributionRequest;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.RequestStatus;
import ec.yawar.distribution.domain.ReservedUnit;
import ec.yawar.distribution.domain.SagaStep;
import ec.yawar.distribution.domain.StatusReason;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A blood request as its hospital and the staff see it. */
@Schema(name = "Request")
record RequestResponse(
        @Schema(description = "Id, also the tracking number shown to the hospital",
                requiredMode = RequiredMode.REQUIRED) UUID id,
        @Schema(description = "Hospital that asked, as in the claim `site` of its users",
                requiredMode = RequiredMode.REQUIRED) String hospitalCode,
        @Schema(requiredMode = RequiredMode.REQUIRED) BloodType bloodType,
        @Schema(requiredMode = RequiredMode.REQUIRED) Component component,
        @Schema(requiredMode = RequiredMode.REQUIRED) int quantity,
        @Schema(requiredMode = RequiredMode.REQUIRED) Priority priority,
        @Schema(requiredMode = RequiredMode.REQUIRED) RequestStatus status,
        @Schema(description = "Why the request is in this status", nullable = true) StatusReason statusReason,
        @Schema(description = "The step ms-inventory has not answered yet", nullable = true) SagaStep pendingStep,
        @Schema(description = "Reservations asked for, without the ones that expired",
                requiredMode = RequiredMode.REQUIRED)
        int attempts,
        @Schema(description = "Reservation of ms-inventory of the last attempt", nullable = true) UUID reservationId,
        @Schema(description = "Only when RESERVED: until when the units are held", nullable = true)
        Instant reservedUntil,
        @Schema(description = "RESERVED and held for less than 5 minutes more; computed when it is read",
                requiredMode = RequiredMode.REQUIRED) boolean reservationExpiringSoon,
        @Schema(description = "Units reserved for the request, the one that expires first first",
                requiredMode = RequiredMode.REQUIRED) List<Unit> units,
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant createdAt,
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant updatedAt,
        @Schema(description = "Version; the ETag of the request is \"<version>\"",
                requiredMode = RequiredMode.REQUIRED) long version) {

    @Schema(name = "RequestUnit")
    record Unit(
            @Schema(description = "Unit (an id of ms-inventory)", requiredMode = RequiredMode.REQUIRED) UUID unitId,
            @Schema(description = "Site that holds the unit", requiredMode = RequiredMode.REQUIRED) UUID bankId,
            @Schema(description = "Expiry of the unit", requiredMode = RequiredMode.REQUIRED) Instant expiresAt) {

        static Unit from(ReservedUnit unit) {
            return new Unit(unit.unitId(), unit.bankId(), unit.expiresAt());
        }
    }

    static RequestResponse from(DistributionRequest request, Instant now) {
        DistributionRequest.Snapshot s = request.snapshot();
        return new RequestResponse(s.id(), s.hospitalCode().value(), s.order().bloodType(), s.order().component(),
                s.order().quantity(), s.order().priority(), s.status(), s.statusReason(), s.pendingStep(),
                s.attempts(), s.reservationId(), s.reservedUntil(), request.reservationExpiringSoon(now),
                s.units().stream().map(Unit::from).toList(), s.createdAt(), s.updatedAt(), s.version());
    }
}
