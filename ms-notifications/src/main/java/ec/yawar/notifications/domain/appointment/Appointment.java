package ec.yawar.notifications.domain.appointment;

import ec.yawar.notifications.domain.message.Visit;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

/** Red: it does not follow the events yet. */
public record Appointment(UUID id, UUID donorId, long version, Visit visit, Instant remindAt) {

    public static Appointment unknown(UUID id, UUID donorId) {
        return new Appointment(id, donorId, -1, null, null);
    }

    public boolean active() {
        return visit != null;
    }

    public Appointment booked(long version, Visit visit, Instant bookedAt, Duration lead) {
        return this;
    }

    public Appointment cancelled(long version) {
        return this;
    }

    public Appointment donated() {
        return this;
    }

    public Appointment reminded() {
        return this;
    }
}
