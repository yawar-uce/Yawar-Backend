package ec.yawar.appointments.interfaces.rest;

import ec.yawar.appointments.application.AppointmentView;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;

@Schema(name = "AppointmentResponse", description = "A donor's appointment, with its point and the start of its slot",
        requiredProperties = {"id", "slotId", "pointId", "pointName", "pointAddress", "startsAt", "status",
                "cancelReason", "etag"})
record AppointmentResponse(
        UUID id,
        @Schema(description = "Slot of the appointment; null only for a CANCELLED appointment whose slot no longer exists",
                nullable = true) UUID slotId,
        UUID pointId,
        @Schema(description = "Name of the donation point") String pointName,
        @Schema(description = "Address of the donation point") String pointAddress,
        @Schema(description = "Start of the slot (UTC instant; the point works in America/Guayaquil)") Instant startsAt,
        AppointmentStatus status,
        @Schema(description = "Why it was cancelled; null unless CANCELLED. A rescheduled appointment stays BOOKED, so "
                + "RESCHEDULED never appears here", allowableValues = {"DONOR", "POINT_CLOSED"}, nullable = true)
        CancelReason cancelReason,
        @Schema(description = "The ETag of this appointment (what to send in If-Match), also repeated in the ETag header "
                + "of single-appointment answers; present here so a list needs no second call",
                example = "\"0\"") String etag) {

    static AppointmentResponse from(AppointmentView v) {
        return new AppointmentResponse(v.id().value(), v.slotId() == null ? null : v.slotId().value(),
                v.pointId().value(), v.pointName(), v.pointAddress(), v.startsAt(), v.status(), v.cancelReason(),
                etag(v));
    }

    static String etag(AppointmentView v) {
        return "\"" + v.version() + "\"";
    }
}
