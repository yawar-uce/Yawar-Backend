package ec.yawar.inventory.interfaces.rest;

import ec.yawar.inventory.application.port.out.InventoryQueries.Summary;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.Component;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.media.Schema.RequiredMode;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** The dashboard of the inventory: stock by blood type, units in quarantine and units about to expire. */
@Schema(name = "StockSummary")
record StockSummaryResponse(
        @Schema(requiredMode = RequiredMode.REQUIRED) Instant generatedAt,
        @Schema(description = "Available units per blood type; always the eight types, zero included",
                requiredMode = RequiredMode.REQUIRED) List<TypeTotal> byBloodType,
        @Schema(description = "AVAILABLE units that have not expired", requiredMode = RequiredMode.REQUIRED)
        long available,
        @Schema(description = "Units in QUARANTINE", requiredMode = RequiredMode.REQUIRED) long quarantined,
        @Schema(description = "Units RESERVED", requiredMode = RequiredMode.REQUIRED) long reserved,
        @Schema(description = "Units IN_TRANSIT", requiredMode = RequiredMode.REQUIRED) long inTransit,
        @Schema(description = "Available units that expire within `expiringWithinDays` days",
                requiredMode = RequiredMode.REQUIRED) long expiringSoon,
        @Schema(description = "Window of `expiringSoon`, in days (service configuration)",
                requiredMode = RequiredMode.REQUIRED) int expiringWithinDays,
        @Schema(description = "Stocks below their minimum right now", requiredMode = RequiredMode.REQUIRED)
        List<Critical> critical) {

    @Schema(name = "BloodTypeTotal")
    record TypeTotal(@Schema(requiredMode = RequiredMode.REQUIRED) BloodType bloodType,
            @Schema(requiredMode = RequiredMode.REQUIRED) long available) {
    }

    @Schema(name = "CriticalStock")
    record Critical(@Schema(requiredMode = RequiredMode.REQUIRED) UUID bankId,
            @Schema(requiredMode = RequiredMode.REQUIRED) BloodType bloodType,
            @Schema(requiredMode = RequiredMode.REQUIRED) Component component) {
    }

    static StockSummaryResponse from(Summary s, Instant now, int expiringDays) {
        return new StockSummaryResponse(now,
                s.byBloodType().stream().map(t -> new TypeTotal(t.bloodType(), t.available())).toList(),
                s.available(), s.quarantined(), s.reserved(), s.inTransit(), s.expiringSoon(), expiringDays,
                s.critical().stream().map(c -> new Critical(c.bankId(), c.bloodType(), c.component())).toList());
    }
}
