package ec.yawar.distribution.interfaces.rest;

import ec.yawar.distribution.domain.BloodType;
import ec.yawar.distribution.domain.Component;
import ec.yawar.distribution.domain.HospitalCode;
import ec.yawar.distribution.domain.Priority;
import ec.yawar.distribution.domain.UnitsOrder;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.Optional;

/** What a hospital asks for. Only logistics has to say which hospital; the one of a hospital user is in the token. */
@Schema(name = "CreateRequest")
record CreateRequest(
        @Schema(description = "Hospital that needs the units, in the format of the claim `site`. Required for "
                + "logistics; a hospital leaves it out", nullable = true)
        @Size(max = HospitalCode.MAX_LENGTH) @Pattern(regexp = HospitalCode.FORMAT_REGEX) String hospitalCode,
        @NotNull BloodType bloodType,
        @NotNull Component component,
        @Schema(description = "Units; all of them are reserved or none")
        @NotNull @Min(1) @Max(UnitsOrder.MAX_QUANTITY) Integer quantity,
        @NotNull Priority priority) {

    Optional<HospitalCode> hospital() {
        return Optional.ofNullable(hospitalCode).map(HospitalCode::new);
    }

    UnitsOrder toOrder() {
        return new UnitsOrder(bloodType, component, quantity, priority);
    }
}
