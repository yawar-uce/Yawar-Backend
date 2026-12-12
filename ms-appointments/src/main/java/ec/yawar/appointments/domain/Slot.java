package ec.yawar.appointments.domain;

import java.time.Instant;
import java.util.Objects;

/**
 * A bookable time slot of a point. Immutable; the invariant is {@code 0 <= booked <= capacity}.
 *
 * <p>{@link #book()} and {@link #release()} only protect that invariant in memory (tests, generation). They are
 * <b>not</b> the reservation: under concurrency the database arbitrates with one conditional
 * {@code UPDATE slot SET booked = booked + 1 ... WHERE booked < capacity} (ADR-048, P6). Never use them as a
 * check-then-act on a slot read earlier.
 */
public record Slot(SlotId id, PointId pointId, Instant startsAt, int capacity, int booked, long version) {

    public Slot {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(pointId, "pointId");
        Objects.requireNonNull(startsAt, "startsAt");
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity must be greater than zero");
        }
        if (booked < 0 || booked > capacity) {
            throw new IllegalArgumentException("booked must be between 0 and capacity");
        }
    }

    public static Slot open(SlotId id, PointId pointId, Instant startsAt, int capacity) {
        return new Slot(id, pointId, startsAt, capacity, 0, 0);
    }

    public int free() {
        return capacity - booked;
    }

    public boolean isFull() {
        return booked >= capacity;
    }

    /** In-memory invariant only; see the class comment. */
    public Slot book() {
        if (isFull()) {
            throw new SlotFullException(id);
        }
        return new Slot(id, pointId, startsAt, capacity, booked + 1, version + 1);
    }

    /** In-memory invariant only; see the class comment. */
    public Slot release() {
        if (booked == 0) {
            throw new IllegalStateException("slot " + id + " has no booking to release");
        }
        return new Slot(id, pointId, startsAt, capacity, booked - 1, version + 1);
    }
}
