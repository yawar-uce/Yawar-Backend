package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.DiscardReason;
import ec.yawar.inventory.domain.UnitStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/** Body of {@code PATCH /units/{id}/state}. */
@Schema(name = "ChangeUnitStateRequest")
record ChangeUnitStateRequest(
        @Schema(description = "Target status. Staff may set QUARANTINE (block the unit) or DISCARDED; any other "
                + "value answers 422 `state-not-settable`", allowableValues = {"QUARANTINE", "DISCARDED"},
                requiredMode = RequiredMode.REQUIRED)
        @NotNull UnitStatus status,
        @Schema(description = "Mandatory when status is DISCARDED (HU-20); EXPIRED is reserved for the expiry job",
                allowableValues = {"COLD_CHAIN_BREACH", "DAMAGED", "CONTAMINATED", "FAILED_SCREENING", "OTHER"},
                nullable = true)
        DiscardReason reason,
        @Schema(description = "Optional free text for a discard or a quarantine; no personal data", maxLength = BloodUnit.MAX_NOTE,
                nullable = true)
        @Size(max = BloodUnit.MAX_NOTE) String note) {
}
