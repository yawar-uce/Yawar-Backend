package ec.yawar.appointments.domain;

import java.util.Objects;
import java.util.UUID;

/** Identifier of an appointment. */
public record AppointmentId(UUID value) {

    public AppointmentId {
        Objects.requireNonNull(value, "appointment id");
    }

    public static AppointmentId newId() {
        return new AppointmentId(UUID.randomUUID());
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
