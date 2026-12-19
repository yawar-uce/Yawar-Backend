package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.port.out.InventoryQueries.UnitPage;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;

/** One page of units, ordered by expiry (the one that expires first first), then id. */
@Schema(name = "UnitPage")
record UnitPageResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) List<UnitResponse> items,
        @Schema(description = "Page number, from 0", requiredMode = RequiredMode.REQUIRED) int page,
        @Schema(description = "Requested page size", requiredMode = RequiredMode.REQUIRED) int size,
        @Schema(description = "Units that match the filters", requiredMode = RequiredMode.REQUIRED) long totalItems,
        @Schema(requiredMode = RequiredMode.REQUIRED) int totalPages) {

    static UnitPageResponse from(UnitPage page, Instant now) {
        int pages = (int) ((page.total() + page.size() - 1) / page.size());
        return new UnitPageResponse(page.items().stream().map(u -> UnitResponse.from(u, now)).toList(), page.page(),
                page.size(), page.total(), pages);
    }
}
