package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.InventoryQueryService.StockLevel;
import ec.yawar.inventory.application.port.out.InventoryQueries.StockLine;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Aggregated stock: counts only, never a unit. This is all a hospital can see of the inventory. */
@Schema(name = "Stock")
record StockResponse(
        @Schema(description = "Instant the counts were taken", requiredMode = RequiredMode.REQUIRED)
        Instant generatedAt,
        @Schema(description = "One line per bank, blood type and component that has available units, plus one line "
                + "with `available` 0 for every combination that ran out and has a minimum above 0",
                requiredMode = RequiredMode.REQUIRED) List<Item> items) {

    @Schema(name = "StockItem")
    record Item(
            @Schema(requiredMode = RequiredMode.REQUIRED) UUID bankId,
            @Schema(requiredMode = RequiredMode.REQUIRED) BloodType bloodType,
            @Schema(requiredMode = RequiredMode.REQUIRED) Component component,
            @Schema(description = "AVAILABLE units that have not expired", requiredMode = RequiredMode.REQUIRED)
            long available,
            @Schema(description = "Expiry of the available unit that expires first; null when `available` is 0",
                    requiredMode = RequiredMode.REQUIRED, nullable = true) Instant earliestExpiry,
            @Schema(description = "True when `available` is below the minimum stock of this bank and blood type",
                    requiredMode = RequiredMode.REQUIRED) boolean critical) {
    }

    static StockResponse from(List<StockLevel> levels, Instant now) {
        return new StockResponse(now, levels.stream().map(level -> {
            StockLine l = level.line();
            return new Item(l.bankId(), l.bloodType(), l.component(), l.available(), l.earliestExpiry(),
                    level.critical());
        }).toList());
    }
}
