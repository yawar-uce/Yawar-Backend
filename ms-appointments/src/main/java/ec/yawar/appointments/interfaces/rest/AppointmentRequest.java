package ec.yawar.appointments.interfaces.rest;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

/** Body of a booking (POST) and of a reschedule (PUT): the slot the donor wants. */
@Schema(name = "AppointmentRequest", description = "The slot to book, or to move the appointment to")
record AppointmentRequest(@NotNull @Schema(description = "Id of the slot, from the free slots of a donation point") UUID slotId) {
}
