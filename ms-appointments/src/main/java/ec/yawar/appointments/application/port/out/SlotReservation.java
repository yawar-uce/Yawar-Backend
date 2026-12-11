package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.Collection;

/**
 * Takes and gives back places of slots. The database arbitrates (P6): {@link #reserve} is one conditional UPDATE,
 * never a read followed by a write. Every method must run inside the caller's transaction.
 */
public interface SlotReservation {

    enum Outcome {
        RESERVED,
        /**
         * No free place left (409 slot-full). Also the answer for a retired slot (kept by a point edit only for the
         * appointments it already has, see {@code SlotRepository#syncRetiredFuture}): no new place is offered
         * there, to a new booking or to a reschedule into it.
         */
        SLOT_FULL,
        /** The point is closed (422 point-closed). */
        POINT_CLOSED,
        /** The slot has started according to the database clock (422 slot-in-the-past). */
        SLOT_IN_PAST,
        SLOT_NOT_FOUND
    }

    /**
     * Takes one place: the point is read {@code FOR SHARE} (so a booking cannot commit after a close has started,
     * RN-04) and then {@code UPDATE slot SET booked = booked + 1 ... WHERE booked < capacity AND NOT retired AND
     * starts_at > now() AND the point is ACTIVE}. When no row changes, a follow-up read tells why.
     */
    Outcome reserve(SlotId slotId);

    /**
     * Gives one place back ({@code booked = booked - 1 WHERE booked > 0}).
     *
     * @return false when nothing could be released (no such slot, or no place taken): the caller treats it as a
     *         broken invariant and rolls back
     */
    boolean release(SlotId slotId);

    /**
     * The database clock: {@code now()} of the current transaction, the same instant the conditional UPDATE of
     * {@link #reserve} compares with. It is the one source of truth for "the slot has started"; the service clock is
     * kept for local dates only.
     */
    Instant databaseNow();

    /**
     * Locks the points of the slots {@code FOR SHARE} and then the slot rows {@code FOR UPDATE} in id order, so
     * transactions touching the same slots in opposite directions queue instead of deadlocking.
     */
    void lockInOrder(Collection<SlotId> slotIds);
}
