package ec.yawar.donors.interfaces.rest;

import ec.yawar.donors.domain.BloodType;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.Sex;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Past;
import jakarta.validation.constraints.Pattern;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

/** Body of {@code PUT /api/v1/donors/me}: the whole editable profile; a field left out or null is cleared. */
@Schema(description = "The editable profile, complete: a field left out or null is cleared")
public record UpdateDonorRequest(
        @Schema(description = "Date of birth", nullable = true) @Past LocalDate birthDate,
        @Schema(description = "Sex, used for the donation interval", nullable = true) Sex sex,
        @Schema(description = "Weight in kilograms, optional", nullable = true)
        @DecimalMin("1") @DecimalMax("499.99") @Digits(integer = 3, fraction = 2) BigDecimal weightKg,
        @Schema(description = "Preferred donation point", nullable = true) UUID preferredPointId,
        @Schema(description = "Declared blood type, unconfirmed until staff confirm it", example = "O+", nullable = true)
        @Pattern(regexp = "(O|A|B|AB)[+-]") String bloodType) {

    ProfileData toProfile() {
        return new ProfileData(birthDate, sex, weightKg, preferredPointId,
                bloodType == null ? null : BloodType.fromLabel(bloodType));
    }

    /** Personal and health data never reach a log. */
    @Override
    public String toString() {
        return "UpdateDonorRequest[…]";
    }
}
