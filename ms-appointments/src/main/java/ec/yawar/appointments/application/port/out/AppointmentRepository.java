package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.PointId;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * Persistence of appointments. Every method that writes or locks must run inside the caller's transaction, so the
 * slot place and the appointment commit or roll back together.
 */
public interface AppointmentRepository {

    Optional<Appointment> findById(AppointmentId id);

    /**
     * Reads and row-locks ({@code FOR UPDATE}) the appointment {@code id} of this donor, until the transaction ends.
     * The query filters on both columns, so another donor's appointment is indistinguishable from a missing one
     * (empty for both) and its row is never locked by a stranger (T01). Cancel and reschedule take this lock first, so
     * two of them on the same appointment run one after the other and each sees the state the previous one
     * committed. Lock order of the service: appointment, then point (share), then slots in id order.
     */
    Optional<Appointment> findOwnedForUpdate(AppointmentId id, DonorId owner);

    /**
     * Reads and row-locks ({@code FOR UPDATE}, in id order) the BOOKED appointments of the point whose slot has not
     * started according to the database clock, until the transaction ends. Used when the point is closed (RN-04), after
     * its row was updated: a booking that committed before the close is listed, and one that starts after it fails on
     * the closed point, so none is left behind. A row that changed while waiting for its lock (cancelled by the
     * donor, moved to another point) is re-checked by the database and left out.
     *
     * <p>This takes the point first and the appointments after it, the opposite of cancel and reschedule (appointment,
     * then point), so a deadlock with them is possible and the caller must be run with the bounded retry.
     */
    List<Appointment> lockFutureBookedOfPoint(PointId pointId);

    /**
     * Takes the transaction-scoped advisory lock of (donor, Idempotency-Key), held until the transaction ends. A
     * repeat of a request that is still running waits here, before it looks the key up and before it takes a place,
     * and then finds the stored appointment instead of competing for the slot. The unique index stays the arbiter
     * (a hash collision only serializes two unrelated requests).
     */
    void lockIdempotencyKey(DonorId donorId, String idempotencyKey);

    /** The appointment this donor created with this Idempotency-Key, if any. */
    Optional<Appointment> findByIdempotencyKey(DonorId donorId, String idempotencyKey);

    /**
     * Inserts a new BOOKED appointment with the key of the request. The partial unique indexes arbitrate RN-02.
     *
     * @throws ec.yawar.appointments.domain.AlreadyBookedException when the donor already has a BOOKED appointment or
     *         an appointment that day (unique violation; the transaction is no longer usable and must roll back)
     * @throws DuplicateIdempotencyKeyException when the donor already used the key (a parallel retry of the request)
     */
    void insert(Appointment appointment, String idempotencyKey);

    /**
     * Writes status, cancel reason and slot data of an appointment read with {@link #findOwnedForUpdate}, and raises
     * the version by one.
     *
     * @return the appointment with its new version
     * @throws StaleAppointmentVersionException when the stored version differs from the one of {@code appointment}
     */
    Appointment update(Appointment appointment);

    /**
     * Reads and row-locks ({@code FOR UPDATE}) the appointment {@code id} whoever owns it, until the transaction
     * ends. For staff operations (intake, YAW-240): the caller is authorized by role, not by ownership. Lock order of
     * intake: the Idempotency-Key (advisory), then this row; it takes no point or slot lock, so it cannot deadlock
     * with booking, cancel, reschedule or closing a point (those take the appointment first, or the point row with a
     * lock that does not conflict with the key-share the donation insert takes on it).
     */
    Optional<Appointment> findByIdForUpdate(AppointmentId id);

    /**
     * {@code UPDATE appointment SET status = 'COMPLETED', version = version + 1 WHERE id = :id AND status = 'BOOKED'}:
     * the conditional update that decides who completes an appointment. The slot counter is not touched.
     *
     * @return the appointment with its new version
     * @throws IllegalStateException when it is no longer BOOKED (cannot happen while the row is locked)
     */
    Appointment complete(Appointment appointment);

    /** Takes the transaction-scoped advisory lock of a donation Idempotency-Key; a parallel repeat waits here. */
    void lockDonationKey(String idempotencyKey);

    /** The donation recorded with this Idempotency-Key, if any. The key is unique across the service. */
    Optional<Donation> findDonationByKey(String idempotencyKey);

    /** Inserts the donation row; {@code donation.appointmentId()} and the key are unique. */
    void insertDonation(Donation donation, String idempotencyKey);

    /**
     * Marks up to {@code limit} BOOKED appointments whose local date is before today (database clock, America/Guayaquil)
     * as NO_SHOW, raising their version: {@code FOR UPDATE SKIP LOCKED} picks them, so a row that a donor, intake or a
     * point close holds is left for the next run, and the status is checked again under the lock. The slot counter is
     * not touched (the place stays taken, like for a donor who came) and nothing is published.
     *
     * @return how many rows changed; fewer than {@code limit} means no more were free to take
     */
    int markPastBookedAsNoShow(int limit);

    /** The local date of the latest donation recorded here for the donor (the local minimum-interval check). */
    Optional<LocalDate> lastDonationDate(DonorId donorId);

    /** The same Idempotency-Key was used before by the same donor (unique(donor_id, idempotency_key)). */
    class DuplicateIdempotencyKeyException extends RuntimeException {
        public DuplicateIdempotencyKeyException(DonorId donorId) {
            super("idempotency key already used by donor " + donorId);
        }
    }

    /** The appointment changed since it was read (the API answers 412 for an If-Match mismatch). */
    class StaleAppointmentVersionException extends RuntimeException {
        public StaleAppointmentVersionException(AppointmentId id) {
            super("appointment " + id + " was modified concurrently");
        }
    }
}
