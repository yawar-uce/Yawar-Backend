package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.UnitsOrder;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;

/** What a hospital asks for. The hospital is not here: it comes from the token. */
@Schema(name = "CreateRequest")
record CreateRequest(
        @NotNull BloodType bloodType,
        @NotNull Component component,
        @Schema(description = "Units; all of them are reserved or none")
        @NotNull @Min(1) @Max(UnitsOrder.MAX_QUANTITY) Integer quantity,
        @NotNull Priority priority) {

    UnitsOrder toOrder() {
        return new UnitsOrder(bloodType, component, quantity, priority);
    }
}
