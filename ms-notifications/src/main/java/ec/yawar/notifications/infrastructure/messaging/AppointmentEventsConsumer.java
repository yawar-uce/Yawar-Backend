package ec.yawar.notifications.infrastructure.messaging;

import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.message.Texts;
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

    private final Messages messages;

    AppointmentEventsConsumer(ConsumerSupport support, Messages messages) {
        super(support);
        this.messages = messages;
    }

    @Override
    public String queue() {
        return QUEUE;
    }

    @Override
    protected void handle(Envelope envelope) {
        Payload payload = Payload.of(envelope);
        UUID donor = payload.id("donorId");
        String source = envelope.eventId().toString();
        switch (envelope.eventType()) {
            case BOOKED -> {
                Visit visit = new Visit(payload.date("date"), payload.optionalInstant("startsAt"),
                        payload.optionalText("pointName"), payload.optionalText("pointAddress"));
                messages.toDonor(source, donor,
                        envelope.aggregateVersion() > 0 ? Texts.rescheduled(visit) : Texts.booked(visit));
            }
            case CANCELLED -> {
                // The donor knows what they cancelled, and a change of slot has its own booking.
                if (POINT_CLOSED.equals(payload.optionalText("reason"))) {
                    messages.toDonor(source, donor, Texts.pointClosed(payload.date("date")));
                }
            }
            case DONATION -> messages.toDonor(source, donor, Texts.donationThanks(payload.date("date")));
            default -> throw payload.invalid("eventType");
        }
    }
}
