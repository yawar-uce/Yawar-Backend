package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.port.out.InventoryQueries.HistoryPage;
import ec.yawar.inventory.domain.UnitStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** One page of the history of a unit, oldest change first. No donor here either (LOPDP). */
@Schema(name = "UnitHistoryPage")
record UnitHistoryResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) UUID unitId,
        @Schema(requiredMode = RequiredMode.REQUIRED) List<Change> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Changes of state recorded for the unit", requiredMode = RequiredMode.REQUIRED)
        long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    @Schema(name = "UnitStatusChange")
    record Change(
            @Schema(description = "Status the unit left; null in the first entry of a unit", nullable = true)
            UnitStatus from,
            @Schema(requiredMode = RequiredMode.REQUIRED) UnitStatus to,
            @Schema(description = "Why, for a discard (a discard reason) and for a unit that goes back to "
                    + "QUARANTINE (COLD_CHAIN_EXCURSION or MANUAL); null otherwise", nullable = true,
                    allowableValues = {"EXPIRED", "COLD_CHAIN_BREACH", "DAMAGED", "CONTAMINATED", "FAILED_SCREENING",
                            "OTHER", "COLD_CHAIN_EXCURSION", "MANUAL"})
            String reason,
            @Schema(description = "Optional note of the staff member who discarded or quarantined the unit",
                    nullable = true) String note,
            @Schema(description = "The cold-chain excursion that quarantined or discarded the unit", nullable = true)
            UUID excursionId,
            @Schema(description = "User id of the staff member who made the change, or `system`",
                    requiredMode = RequiredMode.REQUIRED) String actor,
            @Schema(description = "Instant of the change", requiredMode = RequiredMode.REQUIRED) Instant at) {
    }

    static UnitHistoryResponse from(UUID unitId, HistoryPage page) {
        return new UnitHistoryResponse(unitId, page.items().stream()
                .map(c -> new Change(c.from(), c.to(), c.reason(), c.note(), c.excursionId(), c.actor(), c.at())).toList(),
                page.page(), page.size(), page.total(), Pages.count(page.total(), page.size()));
    }
}
