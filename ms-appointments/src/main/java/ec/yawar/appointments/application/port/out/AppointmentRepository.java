package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.DonorId;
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
