package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Location;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointType;
import java.time.Clock;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;

/**
 * The data of a point as staff send it. {@code type} is only read on creation (a point never changes type). The
 * conversions throw {@link IllegalArgumentException} with the domain rule that failed; the use cases turn that into
 * {@link InvalidPointException}.
 */
public record PointData(PointType type, String name, String address, Double lat, Double lon, LocalDate validFrom,
        LocalDate validTo, List<ScheduleData> schedules) {

    /** One weekly opening window. Times are local to Ecuador. */
    public record ScheduleData(DayOfWeek dayOfWeek, LocalTime opens, LocalTime closes, int slotMinutes, int capacity) {

        PointSchedule toDomain() {
            return new PointSchedule(dayOfWeek, opens, closes, slotMinutes, capacity);
        }
    }

    /**
     * A drive that already ended cannot be created or edited: its validity end date (a local date of Ecuador, last
     * day included) must not be before today there.
     */
    void requireNotExpired(Clock clock) {
        if (validTo != null && validTo.isBefore(LocalDate.now(clock.withZone(DonationPoint.ZONE)))) {
            throw new InvalidPointException("the validity end date must not be in the past");
        }
    }

    Location location() {
        if (lat == null || lon == null) {
            throw new IllegalArgumentException("latitude and longitude are required");
        }
        return new Location(lat, lon);
    }

    List<PointSchedule> domainSchedules() {
        if (schedules == null) {
            throw new IllegalArgumentException("at least one schedule is required");
        }
        return schedules.stream().map(s -> {
            if (s == null) {
                throw new IllegalArgumentException("a schedule entry must not be null");
            }
            return s.toDomain();
        }).toList();
    }
}
