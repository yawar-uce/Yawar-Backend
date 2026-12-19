package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.domain.BloodType;
import io.swagger.v3.oas.annotations.media.Schema;
import java.util.UUID;

/** Body of {@code POST /units/{id}/release}. */
@Schema(name = "ReleaseUnitRequest")
record ReleaseUnitRequest(
        @Schema(description = "Confirmed blood type. Required the first time a unit is released (422 "
                + "`blood-type-required` otherwise); optional when the unit already has one", nullable = true)
        BloodType bloodType,
        @Schema(description = "Fridge that keeps the unit (an id of ms-cold-chain). Needed for cold-chain "
                + "excursions to block the unit; when omitted the fridge already recorded is kept", nullable = true)
        UUID fridgeId) {
}
