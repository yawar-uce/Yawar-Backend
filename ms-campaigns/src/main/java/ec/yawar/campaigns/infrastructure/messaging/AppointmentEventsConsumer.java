package ec.yawar.campaigns.infrastructure.messaging;

import ec.yawar.campaigns.application.AppointmentResults;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The appointments and donations ms-appointments tells about ({@code appointments.appointment.booked},
 * {@code .cancelled} and {@code appointments.donation.recorded}), to count what each campaign achieved. Only the
 * members read here matter: the payloads belong to ms-appointments, which may add others. The version and the instant
 * are the ones of the envelope. The platform runs {@link #handle} in the transaction of the idempotent inbox insert.
 */
@Component
public class AppointmentEventsConsumer extends BaseConsumer {

    public static final String QUEUE_NAME = "campaigns.appointments";
    public static final String BOOKED = "appointments.appointment.booked";
    public static final String CANCELLED = "appointments.appointment.cancelled";
    public static final String DONATION = "appointments.donation.recorded";

    private static final Logger log = LoggerFactory.getLogger(AppointmentEventsConsumer.class);
    /** The appointment only left a place for another one: by contract it changes nothing of the appointment. */
    private static final String RESCHEDULED = "RESCHEDULED";

    private final AppointmentResults results;

    AppointmentEventsConsumer(ConsumerSupport support, AppointmentResults results) {
        super(support);
        this.results = results;
    }

    @Override
    public String queue() {
        return QUEUE_NAME;
    }

    @Override
    protected void handle(Envelope envelope) {
        String type = String.valueOf(envelope.eventType());
        Payloads payload = new Payloads(type, envelope.payload());
        UUID appointmentId = payload.uuid("appointmentId");
        UUID donorId = payload.uuid("donorId");
        switch (type) {
            case BOOKED -> results.booked(appointmentId, donorId, envelope.aggregateVersion(), envelope.occurredAt());
            case CANCELLED -> {
                if (!RESCHEDULED.equals(payload.text("reason"))) {
                    results.cancelled(appointmentId, donorId, envelope.aggregateVersion(), envelope.occurredAt());
                }
            }
            case DONATION -> results.donated(appointmentId, donorId, envelope.occurredAt());
            default -> throw payload.invalid("unexpected event type");
        }
        // The event only: neither an appointment nor a donor is written to a log.
        log.info("Appointment event {} ({}) was followed", envelope.eventId(), type);
    }
}
