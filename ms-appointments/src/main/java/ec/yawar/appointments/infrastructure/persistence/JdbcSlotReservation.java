package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Collection;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Slot places by conditional UPDATE (ADR-048, P6). MANDATORY transactions: the row locks must live until the booking
 * commits, which is the whole point of the {@code FOR SHARE} on the point.
 */
@Repository
class JdbcSlotReservation implements SlotReservation {

    private final JdbcClient jdbc;

    JdbcSlotReservation(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** What the follow-up read of a failed reservation finds in the slot row. */
    private record Diagnosis(boolean started, boolean full) {
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Outcome reserve(SlotId slotId) {
        Optional<UUID> pointId = jdbc.sql("SELECT point_id FROM slot WHERE id = ?").param(slotId.value())
                .query(UUID.class).optional();
        if (pointId.isEmpty()) {
            return Outcome.SLOT_NOT_FOUND;
        }
        // Shared lock on the point until commit: closing a point updates that row, so it waits for this booking, and
        // a booking that starts after the close began waits for it and then sees CLOSED (RN-04).
        jdbc.sql("SELECT 1 FROM donation_point WHERE id = ? FOR SHARE").param(pointId.get()).query(Integer.class)
                .optional();
        int updated = jdbc.sql("UPDATE slot SET booked = booked + 1, version = version + 1 "
                        + "WHERE id = ? AND booked < capacity AND NOT retired AND starts_at > now() "
                        + "AND EXISTS (SELECT 1 FROM donation_point p WHERE p.id = slot.point_id "
                        + "AND p.status = 'ACTIVE')")
                .param(slotId.value()).update();
        if (updated == 1) {
            return Outcome.RESERVED;
        }
        // The point is read by the id found at the start, not through the slot: when the point was closed meanwhile
        // and its free slot deleted with it, the answer is still "point closed", not "slot not found".
        boolean pointActive = jdbc.sql("SELECT status = 'ACTIVE' FROM donation_point WHERE id = ?")
                .param(pointId.get()).query(Boolean.class).optional().orElse(false);
        if (!pointActive) {
            return Outcome.POINT_CLOSED;
        }
        return jdbc.sql("SELECT starts_at <= now() AS started, (booked >= capacity OR retired) AS full "
                        + "FROM slot WHERE id = ?")
                .param(slotId.value())
                .query((rs, n) -> new Diagnosis(rs.getBoolean("started"), rs.getBoolean("full")))
                .optional()
                .map(JdbcSlotReservation::outcomeOf)
                .orElse(Outcome.SLOT_NOT_FOUND);
    }

    private static Outcome outcomeOf(Diagnosis d) {
        if (d.started()) {
            return Outcome.SLOT_IN_PAST;
        }
        // Full, or retired by a point edit (no new place is offered there, so it answers as full). If a place was
        // released between the UPDATE and this read, the answer is still true for the moment of the attempt: the
        // caller may simply try again.
        return Outcome.SLOT_FULL;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public boolean release(SlotId slotId) {
        return jdbc.sql("UPDATE slot SET booked = booked - 1, version = version + 1 WHERE id = ? AND booked > 0")
                .param(slotId.value()).update() == 1;
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Instant databaseNow() {
        return jdbc.sql("SELECT now()").query(OffsetDateTime.class).single().toInstant();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockInOrder(Collection<SlotId> slotIds) {
        if (slotIds.isEmpty()) {
            return;
        }
        String ids = slotIds.stream().map(id -> id.value().toString()).collect(Collectors.joining(",", "{", "}"));
        // Points first (ordered), then slots (ordered): the same order everywhere, so no lock cycles.
        jdbc.sql("SELECT id FROM donation_point WHERE id IN (SELECT point_id FROM slot WHERE id = ANY (?::uuid[])) "
                        + "ORDER BY id FOR SHARE")
                .param(ids).query(UUID.class).list();
        jdbc.sql("SELECT id FROM slot WHERE id = ANY (?::uuid[]) ORDER BY id FOR UPDATE").param(ids)
                .query(UUID.class).list();
    }
}
