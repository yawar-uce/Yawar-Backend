package ec.yawar.appointments.domain;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Objects;
import lombok.Getter;

/**
 * Donation point aggregate: a fixed point or a temporary drive with a weekly schedule. Dates of the validity window
 * are local dates in Ecuador, both inclusive; a FIXED point has none. {@code version} is set by persistence
 * (If-Match / ETag).
 */
@Getter
public class DonationPoint {

    public static final ZoneId ZONE = ZoneId.of("America/Guayaquil");

    private final PointId id;
    private final PointType type;
    private String name;
    private String address;
    private Location location;
    private LocalDate validFrom;
    private LocalDate validTo;
    private List<PointSchedule> schedules;
    private PointStatus status;
    private final long version;

    private DonationPoint(PointId id, PointType type, String name, String address, Location location,
            LocalDate validFrom, LocalDate validTo, List<PointSchedule> schedules, PointStatus status, long version) {
        this.id = id;
        this.type = type;
        this.status = status;
        this.version = version;
        apply(name, address, location, validFrom, validTo, schedules);
    }

    public static DonationPoint create(PointType type, String name, String address, Location location,
            LocalDate validFrom, LocalDate validTo, List<PointSchedule> schedules) {
        Objects.requireNonNull(type, "type");
        return new DonationPoint(PointId.newId(), type, name, address, location, validFrom, validTo, schedules,
                PointStatus.ACTIVE, 0);
    }

    /** Rebuilds a stored point; the same validation applies. */
    public static DonationPoint restore(PointId id, PointType type, String name, String address, Location location,
            LocalDate validFrom, LocalDate validTo, List<PointSchedule> schedules, PointStatus status, long version) {
        return new DonationPoint(Objects.requireNonNull(id, "id"), Objects.requireNonNull(type, "type"), name,
                address, location, validFrom, validTo, schedules, Objects.requireNonNull(status, "status"), version);
    }

    /**
     * Replaces the editable data (the type never changes) with the same validation as creation. A closed point
     * cannot be edited. The caller regenerates the slots afterwards (ADR-048, "Editing a point").
     */
    public void update(String name, String address, Location location, LocalDate validFrom, LocalDate validTo,
            List<PointSchedule> schedules) {
        if (status == PointStatus.CLOSED) {
            throw new PointClosedException(id);
        }
        apply(name, address, location, validFrom, validTo, schedules);
    }

    /**
     * Closes the point for good.
     *
     * @return true only when the state changed, so the caller cancels future appointments once (RN-04)
     */
    public boolean close() {
        if (status == PointStatus.CLOSED) {
            return false;
        }
        status = PointStatus.CLOSED;
        return true;
    }

    public boolean isClosed() {
        return status == PointStatus.CLOSED;
    }

    /**
     * Whether donors may see and book this point at the given moment: it is ACTIVE and, when temporary, its local
     * validity end date has not passed. A temporary drive is bookable in advance (also before {@code validFrom});
     * its slots exist only inside the window. A closed point is never offered. The persistence query must mirror
     * this rule (ADR-048, "Visibility of a TEMPORARY point").
     */
    public boolean isOpenForBooking(Instant at) {
        Objects.requireNonNull(at, "at");
        if (status != PointStatus.ACTIVE) {
            return false;
        }
        return type == PointType.FIXED || !at.atZone(ZONE).toLocalDate().isAfter(validTo);
    }

    /** Whether slots may exist on the local date: always for a fixed point, inside the window for a drive. */
    public boolean isValidOn(LocalDate date) {
        if (type == PointType.FIXED) {
            return true;
        }
        return !date.isBefore(validFrom) && !date.isAfter(validTo);
    }

    private void apply(String name, String address, Location location, LocalDate validFrom, LocalDate validTo,
            List<PointSchedule> schedules) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("name is required");
        }
        if (address == null || address.isBlank()) {
            throw new IllegalArgumentException("address is required");
        }
        Objects.requireNonNull(location, "location");
        if (type == PointType.TEMPORARY) {
            if (validFrom == null || validTo == null) {
                throw new IllegalArgumentException("a temporary point needs a validity window");
            }
            if (validTo.isBefore(validFrom)) {
                throw new IllegalArgumentException("the validity window must end on or after its start");
            }
        } else if (validFrom != null || validTo != null) {
            throw new IllegalArgumentException("a fixed point has no validity window");
        }
        if (schedules == null || schedules.isEmpty()) {
            throw new IllegalArgumentException("at least one schedule is required");
        }
        if (schedules.stream().anyMatch(Objects::isNull)) {
            throw new IllegalArgumentException("a schedule entry must not be null");
        }
        for (int i = 0; i < schedules.size(); i++) {
            for (int j = i + 1; j < schedules.size(); j++) {
                if (schedules.get(i).overlaps(schedules.get(j))) {
                    throw new IllegalArgumentException("schedules of the same day must not overlap");
                }
            }
        }
        this.name = name.strip();
        this.address = address.strip();
        this.location = location;
        this.validFrom = validFrom;
        this.validTo = validTo;
        this.schedules = List.copyOf(schedules);
    }
}
