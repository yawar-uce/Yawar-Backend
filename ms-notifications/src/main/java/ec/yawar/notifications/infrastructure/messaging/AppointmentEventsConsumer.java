package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.appointment.Appointments;
import ec.yawar.notifications.domain.message.Visit;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** Tells the donors about their appointments and donations. */
@Component
class AppointmentEventsConsumer extends BaseConsumer {

    static final String QUEUE = "notifications.appointments";
    static final String BOOKED = "appointments.appointment.booked";
    static final String CANCELLED = "appointments.appointment.cancelled";
    static final String DONATION = "appointments.donation.recorded";

    private static final String POINT_CLOSED = "POINT_CLOSED";
    private static final String RESCHEDULED = "RESCHEDULED";

    private final Appointments appointments;

    AppointmentEventsConsumer(ConsumerSupport support, Appointments appointments) {
        super(support);
        this.appointments = appointments;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payload payload = Payload.of(envelope);
        UUID donor = payload.id("donorId");
        UUID id = payload.id("appointmentId");
        long version = envelope.aggregateVersion();
        String source = envelope.eventId().toString();
        switch (envelope.eventType()) {
            case BOOKED -> appointments.booked(source, id, donor, version, envelope.occurredAt(),
                    new Visit(payload.date("date"), payload.optionalInstant("startsAt"),
                            payload.optionalText("pointName"), payload.optionalText("pointAddress")));
            case CANCELLED -> cancelled(payload, source, id, donor, version);
            case DONATION -> appointments.donated(source, id, donor, payload.date("date"));
            default -> throw payload.invalid("eventType");
        }
    }

    private void cancelled(Payload payload, String source, UUID id, UUID donor, long version) {
        String reason = payload.optionalText("reason");
        if (POINT_CLOSED.equals(reason)) {
            appointments.pointClosed(source, id, donor, version, payload.date("date"));
        } else if (!RESCHEDULED.equals(reason)) {
            // The donor knows what they cancelled: there is only nothing to remind any more.
            appointments.cancelledByDonor(id, donor, version);
        }
        // RESCHEDULED only frees the old place: the booking of the new one, with the same version, says the rest.
    }
}
