package ec.yawar.appointments.domain;

import java.time.DayOfWeek;
import java.time.Duration;
import java.time.LocalTime;
import java.util.Objects;

/**
 * Weekly opening window of a point: on {@code dayOfWeek} it opens at {@code opens}, closes at {@code closes}, and
 * is cut in slots of {@code slotMinutes}, each with {@code capacity} places. Times are local to Ecuador.
 * The window must be an exact multiple of the slot length, so no slot ends after closing time. A window ending at
 * midnight is not expressible ({@code closes} is a time of the same day, so it must be before 24:00). A slot lasts
 * at least {@value #MIN_SLOT_MINUTES} minutes, so a mistyped length cannot generate thousands of slots a day.
 */
public record PointSchedule(DayOfWeek dayOfWeek, LocalTime opens, LocalTime closes, int slotMinutes, int capacity) {

    public static final int MIN_SLOT_MINUTES = 5;

    public PointSchedule {
        Objects.requireNonNull(dayOfWeek, "dayOfWeek");
        Objects.requireNonNull(opens, "opens");
        Objects.requireNonNull(closes, "closes");
        if (!opens.isBefore(closes)) {
            throw new IllegalArgumentException("opening time must be before closing time");
        }
        if (slotMinutes < MIN_SLOT_MINUTES) {
            throw new IllegalArgumentException("slot length must be at least " + MIN_SLOT_MINUTES + " minutes");
        }
        if (capacity <= 0) {
            throw new IllegalArgumentException("capacity per slot must be greater than zero");
        }
        if (windowMinutes(opens, closes) % slotMinutes != 0) {
            throw new IllegalArgumentException("the opening window must be a multiple of the slot length");
        }
    }

    public int slotsPerDay() {
        return (int) (windowMinutes(opens, closes) / slotMinutes);
    }

    /** True when both windows fall on the same day and share any time. */
    public boolean overlaps(PointSchedule other) {
        return dayOfWeek == other.dayOfWeek && opens.isBefore(other.closes) && other.opens.isBefore(closes);
    }

    private static long windowMinutes(LocalTime opens, LocalTime closes) {
        return Duration.between(opens, closes).toMinutes();
    }
}
