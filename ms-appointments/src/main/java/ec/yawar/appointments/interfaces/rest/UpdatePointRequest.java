package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.PointData;
import ec.yawar.appointments.domain.PointStatus;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.DecimalMax;
import jakarta.validation.constraints.DecimalMin;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;
import java.util.List;

@Schema(name = "UpdatePointRequest", description = "Full replacement of the editable data of a point; its type never changes")
record UpdatePointRequest(
        @Schema(example = "Cruz Roja Quito") @NotBlank @Size(max = 120) String name,
        @Schema(example = "Av. Colombia y Elia Liut") @NotBlank @Size(max = 250) String address,
        @Schema(description = "Latitude of the point", example = "-0.2102")
        @NotNull @DecimalMin("-90") @DecimalMax("90") Double lat,
        @Schema(description = "Longitude of the point", example = "-78.5043")
        @NotNull @DecimalMin("-180") @DecimalMax("180") Double lon,
        @Schema(description = "First day of a TEMPORARY point (local date, inclusive); null for a FIXED point")
        LocalDate validFrom,
        @Schema(description = "Last day of a TEMPORARY point (local date, inclusive); null for a FIXED point")
        LocalDate validTo,
        @Schema(description = "Weekly schedule; windows of the same day must not overlap")
        @NotEmpty @Size(min = 1, max = 28) List<@Valid @NotNull ScheduleDto> schedules,
        @Schema(description = "ACTIVE (default) keeps the point open; CLOSED closes it for good and is idempotent")
        PointStatus status) {

    PointData toData() {
        return new PointData(null, name, address, lat, lon, validFrom, validTo,
                schedules.stream().map(ScheduleDto::toData).toList());
    }

    boolean closes() {
        return status == PointStatus.CLOSED;
    }
}
