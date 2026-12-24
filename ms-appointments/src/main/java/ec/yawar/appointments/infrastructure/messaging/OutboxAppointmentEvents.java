package ec.yawar.appointments.infrastructure.messaging;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Instant;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * {@link AppointmentEvents} on the transactional outbox of yawar-platform: the rows are written in the caller's
 * transaction and the relay publishes them to {@code yawar.events} after commit. Nothing is ever sent to RabbitMQ
 * from here. No payload holds personal data (LOPDP): identifiers,
 * dates and, in a booking, the public name and address of the donation point.
 *
 * <p><b>No ordering guarantee.</b> Delivery is at-least-once and the events of one transaction, or of one
 * appointment, may reach a consumer in any order: the relay sends a whole batch before it awaits the confirms, rows
 * are retried later, and several replicas split the rows. Consumers deduplicate by {@code eventId} (inbox) and must not
 * rely on arrival order.
 *
 * <p><b>The pair of a reschedule.</b> {@code cancelled(RESCHEDULED)} names the freed slot and {@code booked} names
 * the new slot of the same {@code appointmentId}; they are correlated by {@code appointmentId} and {@code slotId}.
 * Both rows carry the same {@code aggregateVersion} (the appointment version after the move: one bump, one fact).
 * Contract rule: a {@code cancelled} with reason RESCHEDULED never changes the state of the appointment (it only frees
 * the slot it names); for an equal {@code aggregateVersion}, {@code booked} wins.
 */
@Component
class OutboxAppointmentEvents implements AppointmentEvents {

    static final String BOOKED = "appointments.appointment.booked";
    static final String CANCELLED = "appointments.appointment.cancelled";
    static final String DONATION_RECORDED = "appointments.donation.recorded";
    private static final String AGGREGATE = "appointment";

    private final Outbox outbox;
    private final DonationPointRepository points;

    OutboxAppointmentEvents(Outbox outbox, DonationPointRepository points) {
        this.outbox = outbox;
        this.points = points;
    }

    /**
     * Payload of {@value #BOOKED}. The time and the public place are those of the moment of the booking (YAW-396), so a
     * consumer can tell the donor where to go without asking this service (C-02).
     */
    public record Booked(UUID appointmentId, UUID donorId, UUID slotId, UUID pointId, LocalDate date,
            Instant startsAt, String pointName, String pointAddress) {
    }

    /** Payload of {@value #CANCELLED}. */
    public record Cancelled(UUID appointmentId, UUID donorId, UUID slotId, UUID pointId, LocalDate date,
            CancelReason reason) {
    }

    /**
     * Payload of {@value #DONATION_RECORDED}: exactly these six fields. No clinical data, no staff identity, no names.
     */
    public record DonationRecorded(UUID donationId, UUID appointmentId, UUID donorId, UUID pointId, Instant donatedAt,
            LocalDate date) {
    }

    @Override
    public void donationRecorded(Donation d, long appointmentVersion) {
        outbox.append(OutboxMessage.event(DONATION_RECORDED, AGGREGATE, d.appointmentId().toString(),
                appointmentVersion, new DonationRecorded(d.id(), d.appointmentId().value(), d.donorId().value(),
                        d.pointId().value(), d.donatedAt(), d.date())));
    }

    @Override
    public void booked(Appointment a) {
        appendBooked(a);
    }

    @Override
    public void cancelled(Appointment a) {
        CancelReason reason = a.getCancelReason();
        if (reason == null || reason == CancelReason.RESCHEDULED) {
            throw new IllegalArgumentException("a cancelled appointment carries DONOR or POINT_CLOSED");
        }
        appendCancelled(a, Placement.of(a), reason);
    }

    @Override
    public void rescheduled(Placement left, Appointment moved) {
        appendCancelled(moved, left, CancelReason.RESCHEDULED);
        appendBooked(moved);
    }

    private void appendBooked(Appointment a) {
        DonationPoint point = points.findById(a.getPointId()).orElseThrow(() ->
                new IllegalStateException("appointment " + a.getId() + " names a point that does not exist"));
        outbox.append(OutboxMessage.event(BOOKED, AGGREGATE, a.getId().toString(), a.getVersion(),
                new Booked(a.getId().value(), a.getDonorId().value(), a.getSlotId().value(),
                        a.getPointId().value(), a.getDate(), a.getStartsAt(), point.getName(),
                        point.getAddress())));
    }

    private void appendCancelled(Appointment a, Placement place, CancelReason reason) {
        outbox.append(OutboxMessage.event(CANCELLED, AGGREGATE, a.getId().toString(), a.getVersion(),
                new Cancelled(a.getId().value(), a.getDonorId().value(), place.slotId().value(),
                        place.pointId().value(), place.date(), reason)));
    }
}
