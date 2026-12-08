package ec.yawar.donors.interfaces.rest;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;

/** Body of {@code PUT /api/v1/donors/{donorId}/blood-type}. */
record ConfirmBloodTypeRequest(
        @Schema(description = "Blood type determined by staff", example = "O+")
        @NotNull @Pattern(regexp = "(O|A|B|AB)[+-]") String bloodType) {

    /** Health data stays out of logs. */
    @Override
    public String toString() {
        return "ConfirmBloodTypeRequest[…]";
    }
}
