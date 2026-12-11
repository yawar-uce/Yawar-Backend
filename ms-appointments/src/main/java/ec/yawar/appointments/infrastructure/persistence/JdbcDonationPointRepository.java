package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Location;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointStatus;
import ec.yawar.appointments.domain.PointType;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcDonationPointRepository implements DonationPointRepository {

    private static final String COLUMNS = "id, type, name, address, lat, lon, valid_from, valid_to, status, version";

    // Mirrors DonationPoint.isOpenForBooking: ACTIVE and, for a drive, the local date (America/Guayaquil) is not
    // after valid_to. Being before valid_from is fine: a drive can be booked in advance.
    private static final String OPEN_FOR_BOOKING = "status = 'ACTIVE' AND (type = 'FIXED' "
            + "OR (?::timestamptz AT TIME ZONE 'America/Guayaquil')::date <= valid_to)";

    private final JdbcClient jdbc;

    JdbcDonationPointRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** The point columns, read before (and apart from) its schedules. */
    private record PointRow(UUID id, PointType type, String name, String address, Location location,
            LocalDate validFrom, LocalDate validTo, PointStatus status, long version) {
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<DonationPoint> findById(PointId id) {
        List<PointRow> rows = jdbc.sql("SELECT " + COLUMNS + " FROM donation_point WHERE id = ?")
                .param(id.value()).query((rs, n) -> row(rs)).list();
        return assemble(rows).stream().findFirst();
    }

    // Not readOnly: PostgreSQL refuses row locks in a read-only transaction. MANDATORY: outside a transaction the
    // lock would be released at once and protect nothing.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<DonationPoint> findByIdForShare(PointId id) {
        List<PointRow> rows = jdbc.sql("SELECT " + COLUMNS + " FROM donation_point WHERE id = ? FOR SHARE")
                .param(id.value()).query((rs, n) -> row(rs)).list();
        return assemble(rows).stream().findFirst();
    }

    @Override
    @Transactional(readOnly = true)
    public List<DonationPoint> findOpenForBooking(Instant at) {
        List<PointRow> rows = jdbc.sql("SELECT " + COLUMNS + " FROM donation_point WHERE " + OPEN_FOR_BOOKING
                        + " ORDER BY name, id")
                .param(at.atOffset(ZoneOffset.UTC)).query((rs, n) -> row(rs)).list();
        return assemble(rows);
    }

    @Override
    @Transactional(readOnly = true)
    public List<DonationPoint> findOpenForBooking(Instant at, int limit, long offset) {
        List<PointRow> rows = jdbc.sql("SELECT " + COLUMNS + " FROM donation_point WHERE " + OPEN_FOR_BOOKING
                        + " ORDER BY name, id LIMIT ? OFFSET ?")
                .params(at.atOffset(ZoneOffset.UTC), limit, offset).query((rs, n) -> row(rs)).list();
        return assemble(rows);
    }

    @Override
    @Transactional(readOnly = true)
    public List<PointId> findOpenForBookingIds(Instant at) {
        return jdbc.sql("SELECT id FROM donation_point WHERE " + OPEN_FOR_BOOKING + " ORDER BY name, id")
                .param(at.atOffset(ZoneOffset.UTC))
                .query((rs, n) -> new PointId(rs.getObject("id", UUID.class))).list();
    }

    @Override
    @Transactional
    public DonationPoint save(DonationPoint point) {
        long next = point.getVersion() + 1;
        int updated = jdbc.sql("UPDATE donation_point SET name = ?, address = ?, lat = ?, lon = ?, valid_from = ?, "
                        + "valid_to = ?, status = ?, version = ?, updated_at = now() WHERE id = ? AND version = ?")
                .params(point.getName(), point.getAddress(), point.getLocation().lat(), point.getLocation().lon(),
                        point.getValidFrom(), point.getValidTo(), point.getStatus().name(), next,
                        point.getId().value(), point.getVersion())
                .update();
        if (updated == 0) {
            boolean exists = jdbc.sql("SELECT count(*) FROM donation_point WHERE id = ?")
                    .param(point.getId().value()).query(Long.class).single() > 0;
            if (exists || point.getVersion() != 0) {
                throw new StalePointVersionException(point.getId());
            }
            try {
                insert(point);
            } catch (DuplicateKeyException e) {
                // Another transaction inserted the same id between our check and our insert.
                throw new StalePointVersionException(point.getId());
            }
            next = 0;
        }
        jdbc.sql("DELETE FROM point_schedule WHERE point_id = ?").param(point.getId().value()).update();
        for (PointSchedule s : point.getSchedules()) {
            jdbc.sql("INSERT INTO point_schedule (point_id, day_of_week, opens, closes, slot_minutes, capacity) "
                            + "VALUES (?, ?, ?, ?, ?, ?)")
                    .params(point.getId().value(), s.dayOfWeek().getValue(), s.opens(), s.closes(), s.slotMinutes(),
                            s.capacity())
                    .update();
        }
        return DonationPoint.restore(point.getId(), point.getType(), point.getName(), point.getAddress(),
                point.getLocation(), point.getValidFrom(), point.getValidTo(), point.getSchedules(),
                point.getStatus(), next);
    }

    private void insert(DonationPoint point) {
        jdbc.sql("INSERT INTO donation_point (id, type, name, address, lat, lon, valid_from, valid_to, status, version) "
                        + "VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, 0)")
                .params(point.getId().value(), point.getType().name(), point.getName(), point.getAddress(),
                        point.getLocation().lat(), point.getLocation().lon(), point.getValidFrom(),
                        point.getValidTo(), point.getStatus().name())
                .update();
    }

    private static PointRow row(ResultSet rs) throws SQLException {
        return new PointRow(rs.getObject("id", UUID.class), PointType.valueOf(rs.getString("type")),
                rs.getString("name"), rs.getString("address"),
                new Location(rs.getDouble("lat"), rs.getDouble("lon")), rs.getObject("valid_from", LocalDate.class),
                rs.getObject("valid_to", LocalDate.class), PointStatus.valueOf(rs.getString("status")),
                rs.getLong("version"));
    }

    /** One query for the schedules of all the points, then the aggregates are built in memory. */
    private List<DonationPoint> assemble(List<PointRow> rows) {
        if (rows.isEmpty()) {
            return List.of();
        }
        String ids = rows.stream().map(r -> r.id().toString()).collect(Collectors.joining(",", "{", "}"));
        Map<UUID, List<PointSchedule>> schedules = new HashMap<>();
        jdbc.sql("SELECT point_id, day_of_week, opens, closes, slot_minutes, capacity FROM point_schedule "
                        + "WHERE point_id = ANY (?::uuid[]) ORDER BY point_id, day_of_week, opens")
                .param(ids)
                .query((rs, n) -> {
                    schedules.computeIfAbsent(rs.getObject("point_id", UUID.class), k -> new ArrayList<>())
                            .add(new PointSchedule(DayOfWeek.of(rs.getInt("day_of_week")),
                                    rs.getObject("opens", LocalTime.class), rs.getObject("closes", LocalTime.class),
                                    rs.getInt("slot_minutes"), rs.getInt("capacity")));
                    return 0;
                })
                .list();
        List<DonationPoint> points = new ArrayList<>();
        for (PointRow r : rows) {
            points.add(DonationPoint.restore(new PointId(r.id()), r.type(), r.name(), r.address(), r.location(),
                    r.validFrom(), r.validTo(), schedules.getOrDefault(r.id(), List.of()), r.status(), r.version()));
        }
        return points;
    }
}
