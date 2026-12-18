package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.port.out.InventoryQueries.HistoryPage;
import ec.yawar.inventory.domain.DiscardReason;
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
            @Schema(description = "Only when `to` is DISCARDED: why", nullable = true) DiscardReason reason,
            @Schema(description = "Only when `to` is DISCARDED: optional note of the staff member", nullable = true)
            String note,
            @Schema(description = "User id of the staff member who made the change, or `system`",
                    requiredMode = RequiredMode.REQUIRED) String actor,
            @Schema(description = "Instant of the change", requiredMode = RequiredMode.REQUIRED) Instant at) {
    }

    static UnitHistoryResponse from(UUID unitId, HistoryPage page) {
        int pages = (int) ((page.total() + page.size() - 1) / page.size());
        return new UnitHistoryResponse(unitId, page.items().stream()
                .map(c -> new Change(c.from(), c.to(), c.reason(), c.note(), c.actor(), c.at())).toList(),
                page.page(), page.size(), page.total(), pages);
    }
}
