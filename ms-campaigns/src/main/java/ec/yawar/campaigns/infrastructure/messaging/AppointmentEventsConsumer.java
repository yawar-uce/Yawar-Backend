package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import org.springframework.stereotype.Component;

/** The appointments and donations ms-appointments tells about. Nothing is done with them yet. */
@Component
public class AppointmentEventsConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.appointments";
    public static final String BOOKED = "appointments.appointment.booked";
    public static final String CANCELLED = "appointments.appointment.cancelled";
    public static final String DONATION = "appointments.donation.recorded";

    AppointmentEventsConsumer(ConsumerSupport support) {
        super(support);
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        // Nothing yet.
    }
}
