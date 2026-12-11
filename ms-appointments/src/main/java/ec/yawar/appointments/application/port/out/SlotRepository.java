package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface SlotRepository {

    /** Slots of the point with free places and {@code from <= startsAt < to}, ordered by start. */
    List<Slot> findFree(PointId pointId, Instant from, Instant to);

    /**
     * Inserts the slots that do not exist yet, keyed by UNIQUE(point_id, starts_at); existing slots (and their
     * {@code booked} count) are left untouched, so regeneration is idempotent.
     *
     * @return the number of slots actually inserted
     */
    int saveAllIfAbsent(Collection<Slot> slots);

    /**
     * Deletes future slots of the point (starting at or after {@code from}) that have no bookings and whose id is not
     * in {@code keep} (the regenerated set), after a point edit. Slots with bookings are kept and their appointments
     * honoured (ADR-048, "Editing a point").
     *
     * @return the number of slots deleted
     */
    int deleteFreeFutureNotIn(PointId pointId, Instant from, Collection<SlotId> keep);
}
