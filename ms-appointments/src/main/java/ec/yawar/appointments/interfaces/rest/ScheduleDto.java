package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.PointData;
import ec.yawar.appointments.domain.PointSchedule;
import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import java.time.DayOfWeek;
import java.time.LocalTime;

/** Weekly opening window of a point, in the request and in the response. Times are local to Ecuador. */
@Schema(name = "PointSchedule", description = "Weekly opening window, cut in slots of slotMinutes with capacity places each",
        requiredProperties = {"dayOfWeek", "opens", "closes", "slotMinutes", "capacity"})
record ScheduleDto(
        @Schema(description = "Day of the week", example = "MONDAY")
        @NotNull DayOfWeek dayOfWeek,
        @Schema(description = "Opening time, local time of Ecuador (HH:mm or HH:mm:ss; always returned as HH:mm:ss)",
                type = "string", example = "08:00:00")
        @NotNull LocalTime opens,
        @Schema(description = "Closing time, local time of Ecuador, after opens; the window must be a multiple of slotMinutes",
                type = "string", example = "12:00:00")
        @NotNull LocalTime closes,
        @Schema(description = "Length of a slot in minutes, at least 5", example = "30", minimum = "5", maximum = "240")
        @Min(5) @Max(240) int slotMinutes,
        @Schema(description = "Donors per slot", example = "4", minimum = "1", maximum = "500")
        @Min(1) @Max(500) int capacity) {

    PointData.ScheduleData toData() {
        return new PointData.ScheduleData(dayOfWeek, opens, closes, slotMinutes, capacity);
    }

    static ScheduleDto from(PointSchedule s) {
        return new ScheduleDto(s.dayOfWeek(), s.opens(), s.closes(), s.slotMinutes(), s.capacity());
    }
}
