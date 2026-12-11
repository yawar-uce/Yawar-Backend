package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import java.time.LocalDate;
import java.util.Objects;

/**
 * Announces what happened to appointments (ADR-048): {@code appointments.appointment.booked} and
 * {@code appointments.appointment.cancelled}. The events carry identifiers only.
 *
 * <p>Every method must run inside the transaction that changed the appointment, so the change and its event commit
 * or roll back together (transactional outbox). Call each method once per real change: a replay of a booking, a
 * repeated cancel or a reschedule to the same slot changes nothing and announces nothing.
 */
public interface AppointmentEvents {

    /** Where an appointment was: the slot, its point and the local date, as the cancelled event reports them. */
    record Placement(SlotId slotId, PointId pointId, LocalDate date) {

        public Placement {
            Objects.requireNonNull(slotId, "slotId");
            Objects.requireNonNull(pointId, "pointId");
            Objects.requireNonNull(date, "date");
        }

        /** The place an appointment holds now; read it before a reschedule changes it. */
        public static Placement of(Appointment appointment) {
            return new Placement(appointment.getSlotId(), appointment.getPointId(), appointment.getDate());
        }
    }

    /** A new BOOKED appointment, as stored (version 0). */
    void booked(Appointment appointment);

    /**
     * An appointment was cancelled with a stored reason ({@link CancelReason#DONOR} or
     * {@link CancelReason#POINT_CLOSED}); {@code cancelled} is the appointment as written, with its new version.
     */
    void cancelled(Appointment cancelled);

    /**
     * An appointment moved: {@code cancelled} with reason RESCHEDULED for the place it left and {@code booked}
     * for the same appointment id in its new place, in the same transaction, both with the same aggregate version.
     * There is no delivery order between the two (nor between any events). A cancelled(RESCHEDULED) never changes the
     * state of the appointment, it only frees the slot it names; for an equal version, booked wins.
     *
     * @param left  the place before the move
     * @param moved the appointment as written after the move, with its new version
     */
    void rescheduled(Placement left, Appointment moved);

    /**
     * A donation was recorded at intake ({@code appointments.donation.recorded}): identifiers, the instant and the
     * local date only, no clinical data and no staff identity. {@code appointmentVersion} is the version after the
     * appointment became COMPLETED.
     */
    void donationRecorded(Donation donation, long appointmentVersion);
}
