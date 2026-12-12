package ec.yawar.appointments.domain;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Domain service: turns the weekly schedule of a point into concrete slots for the next days, in
 * America/Guayaquil (no daylight saving, so a local time maps to exactly one instant).
 *
 * <p>Deterministic for a given clock. Slot ids are derived from (point, start), so generating again produces the
 * same slots; persistence inserts them with {@code ON CONFLICT (point_id, starts_at) DO NOTHING}.
 */
public class SlotGenerator {

    private final Clock clock;

    public SlotGenerator(Clock clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Slots from today (local date) through today + {@code days} - 1, ordered by start; past ones are skipped. */
    public List<Slot> generate(DonationPoint point, int days) {
        if (days <= 0) {
            throw new IllegalArgumentException("days must be positive");
        }
        if (point.isClosed()) {
            return List.of();
        }
        Instant now = clock.instant();
        LocalDate today = now.atZone(DonationPoint.ZONE).toLocalDate();
        List<Slot> slots = new ArrayList<>();
        for (int d = 0; d < days; d++) {
            LocalDate date = today.plusDays(d);
            if (!point.isValidOn(date)) {
                continue;
            }
            for (PointSchedule schedule : point.getSchedules()) {
                if (schedule.dayOfWeek() != date.getDayOfWeek()) {
                    continue;
                }
                for (int i = 0; i < schedule.slotsPerDay(); i++) {
                    Instant startsAt = LocalDateTime.of(date, schedule.opens().plusMinutes((long) i
                            * schedule.slotMinutes())).atZone(DonationPoint.ZONE).toInstant();
                    if (startsAt.isAfter(now)) {
                        slots.add(Slot.open(idFor(point.getId(), startsAt), point.getId(), startsAt,
                                schedule.capacity()));
                    }
                }
            }
        }
        slots.sort(Comparator.comparing(Slot::startsAt));
        return List.copyOf(slots);
    }

    static SlotId idFor(PointId pointId, Instant startsAt) {
        return new SlotId(UUID.nameUUIDFromBytes((pointId + "@" + startsAt).getBytes(StandardCharsets.UTF_8)));
    }
}
