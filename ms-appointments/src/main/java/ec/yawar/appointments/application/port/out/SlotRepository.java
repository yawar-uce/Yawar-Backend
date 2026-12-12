package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

public interface SlotRepository {

    /** One slot by id (plain read, no lock). Point, start time and capacity of a slot never change once created. */
    Optional<Slot> findById(SlotId id);

    /**
     * Slots of the point with free places and {@code from <= startsAt < to}, ordered by start. Retired slots are not
     * listed (see {@link #syncRetiredFuture}).
     */
    List<Slot> findFree(PointId pointId, Instant from, Instant to);

    /**
     * Free slots of several points in one query (no N+1 when listing), ordered by start inside each point. A point
     * without free slots has no entry. Retired slots are not listed.
     */
    Map<PointId, List<Slot>> findFreeForPoints(Collection<PointId> pointIds, Instant from, Instant to);

    /**
     * Inserts the slots that do not exist yet, keyed by UNIQUE(point_id, starts_at); existing slots (and their
     * {@code booked} count) are left untouched, so regeneration is idempotent.
     *
     * @return the number of slots actually inserted
     */
    int saveAllIfAbsent(Collection<Slot> slots);

    /**
     * Edit path: inserts missing slots and aligns the capacity of existing future slots with the given one
     * (ADR-048, "Editing a point"), also for slots that have bookings: their capacity becomes
     * {@code GREATEST(new capacity, booked)}, so {@code booked} never exceeds it and no appointment is touched. Only
     * future slots are touched.
     *
     * @return the number of slots inserted or updated
     */
    int upsertFreeFuture(Collection<Slot> slots);

    /**
     * Deletes future slots of the point (starting at or after {@code from}, and never in the past of the database
     * clock) that have no bookings, that no appointment references (whatever its status) and whose id is not in
     * {@code keep} (the regenerated set), after a point edit or a close. Slots with bookings are kept and their
     * appointments honoured; so are slots that only cancelled appointments point at, so those keep their
     * {@code slotId} (ADR-048, "Editing a point").
     *
     * @return the number of slots deleted
     */
    int deleteFreeFutureNotIn(PointId pointId, Instant from, Collection<SlotId> keep);

    /**
     * Edit path, after {@link #deleteFreeFutureNotIn}: marks as retired every future slot of the point (starting at or
     * after {@code from}, and never in the past of the database clock) that is still there and not in {@code keep},
     * the set the new schedule produces (it has bookings, or appointments that were cancelled); and clears the mark
     * of a retired slot that is in {@code keep}
     * again. A retired slot is not listed, takes no new place (booking or reschedule into it) and keeps honouring the
     * appointments it already has: they can be cancelled or moved out. Runs in the caller's transaction, after the
     * point row was updated, so a booking either committed before the edit (and is counted here) or waits for it.
     *
     * @return the number of slots whose mark changed
     */
    int syncRetiredFuture(PointId pointId, Instant from, Collection<SlotId> keep);
}
