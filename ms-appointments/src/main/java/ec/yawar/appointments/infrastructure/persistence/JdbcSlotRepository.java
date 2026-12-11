package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.BatchPreparedStatementSetter;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcSlotRepository implements SlotRepository {

    private static final String INSERT = "INSERT INTO slot (id, point_id, starts_at, capacity, booked, version) "
            + "VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (point_id, starts_at) ";

    private final JdbcClient jdbc;
    private final JdbcTemplate template;

    JdbcSlotRepository(JdbcClient jdbc, JdbcTemplate template) {
        this.jdbc = jdbc;
        this.template = template;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Slot> findById(SlotId id) {
        return jdbc.sql("SELECT id, point_id, starts_at, capacity, booked, version FROM slot WHERE id = ?")
                .param(id.value())
                .query((rs, n) -> new Slot(new SlotId(rs.getObject("id", UUID.class)),
                        new PointId(rs.getObject("point_id", UUID.class)),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(), rs.getInt("capacity"),
                        rs.getInt("booked"), rs.getLong("version")))
                .optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<Slot> findFree(PointId pointId, Instant from, Instant to) {
        return jdbc.sql("SELECT id, point_id, starts_at, capacity, booked, version FROM slot "
                        + "WHERE point_id = ? AND starts_at >= ? AND starts_at < ? AND booked < capacity "
                        + "AND NOT retired ORDER BY starts_at")
                .params(pointId.value(), utc(from), utc(to))
                .query((rs, n) -> new Slot(new SlotId(rs.getObject("id", UUID.class)),
                        new PointId(rs.getObject("point_id", UUID.class)),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(), rs.getInt("capacity"),
                        rs.getInt("booked"), rs.getLong("version")))
                .list();
    }

    @Override
    @Transactional(readOnly = true)
    public Map<PointId, List<Slot>> findFreeForPoints(Collection<PointId> pointIds, Instant from, Instant to) {
        if (pointIds.isEmpty()) {
            return Map.of();
        }
        String ids = pointIds.stream().map(id -> id.value().toString()).collect(Collectors.joining(",", "{", "}"));
        Map<PointId, List<Slot>> byPoint = new LinkedHashMap<>();
        jdbc.sql("SELECT id, point_id, starts_at, capacity, booked, version FROM slot "
                        + "WHERE point_id = ANY (?::uuid[]) AND starts_at >= ? AND starts_at < ? AND booked < capacity "
                        + "AND NOT retired ORDER BY point_id, starts_at")
                .params(ids, utc(from), utc(to))
                .query((rs, n) -> new Slot(new SlotId(rs.getObject("id", UUID.class)),
                        new PointId(rs.getObject("point_id", UUID.class)),
                        rs.getObject("starts_at", OffsetDateTime.class).toInstant(), rs.getInt("capacity"),
                        rs.getInt("booked"), rs.getLong("version")))
                .list()
                .forEach(slot -> byPoint.computeIfAbsent(slot.pointId(), k -> new ArrayList<>()).add(slot));
        return byPoint;
    }

    @Override
    @Transactional
    public int saveAllIfAbsent(Collection<Slot> slots) {
        // Existing slots (and their booked count) are never touched.
        return batch(INSERT + "DO NOTHING", slots);
    }

    @Override
    @Transactional
    public int upsertFreeFuture(Collection<Slot> slots) {
        // Every future slot the schedule still produces follows the new capacity, but never goes below its booked
        // count (CHECK booked <= capacity): GREATEST reads the row after its lock was granted, so a booking that
        // committed a moment ago is counted.
        return batch(INSERT + "DO UPDATE SET capacity = GREATEST(EXCLUDED.capacity, slot.booked), "
                + "version = slot.version + 1 "
                + "WHERE slot.capacity <> GREATEST(EXCLUDED.capacity, slot.booked) AND slot.starts_at > now()", slots);
    }

    @Override
    public int deleteFreeFutureNotIn(PointId pointId, Instant from, Collection<SlotId> keep) {
        String keepIds = keep.stream().map(id -> id.value().toString()).collect(Collectors.joining(",", "{", "}"));
        // "Future" is enforced against the database clock too, whatever the caller passes as from. A slot that any
        // appointment references (also a CANCELLED one) stays: the appointment keeps its slot_id, a replay of its
        // booking still finds it, and the slotId of its events names an existing row.
        return jdbc.sql("DELETE FROM slot WHERE point_id = ? AND starts_at >= GREATEST(?::timestamptz, now()) "
                        + "AND booked = 0 AND NOT (id = ANY (?::uuid[])) "
                        + "AND NOT EXISTS (SELECT 1 FROM appointment a WHERE a.slot_id = slot.id)")
                .params(pointId.value(), utc(from), keepIds)
                .update();
    }

    @Override
    @Transactional
    public int syncRetiredFuture(PointId pointId, Instant from, Collection<SlotId> keep) {
        String keepIds = keep.stream().map(id -> id.value().toString()).collect(Collectors.joining(",", "{", "}"));
        // "Future" is enforced against the database clock too, whatever the caller passes as from. Whatever future
        // slot is still there and not produced is retired: it has bookings, or only appointments that were cancelled
        // (the delete keeps those rows), and in neither case may it be offered again.
        int retired = jdbc.sql("UPDATE slot SET retired = true, version = version + 1 WHERE point_id = ? "
                        + "AND starts_at >= GREATEST(?::timestamptz, now()) AND NOT retired "
                        + "AND NOT (id = ANY (?::uuid[]))")
                .params(pointId.value(), utc(from), keepIds).update();
        int revived = jdbc.sql("UPDATE slot SET retired = false, version = version + 1 WHERE point_id = ? "
                        + "AND starts_at >= GREATEST(?::timestamptz, now()) AND retired AND id = ANY (?::uuid[])")
                .params(pointId.value(), utc(from), keepIds).update();
        return retired + revived;
    }

    /** One batch; PostgreSQL reports the real row count of each statement, so the sum is the rows affected. */
    private int batch(String sql, Collection<Slot> slots) {
        List<Slot> list = List.copyOf(slots);
        if (list.isEmpty()) {
            return 0;
        }
        int[] counts = template.batchUpdate(sql, new BatchPreparedStatementSetter() {
            @Override
            public void setValues(PreparedStatement ps, int i) throws SQLException {
                Slot s = list.get(i);
                ps.setObject(1, s.id().value());
                ps.setObject(2, s.pointId().value());
                ps.setObject(3, utc(s.startsAt()));
                ps.setInt(4, s.capacity());
                ps.setInt(5, s.booked());
                ps.setLong(6, s.version());
            }

            @Override
            public int getBatchSize() {
                return list.size();
            }
        });
        int affected = 0;
        for (int c : counts) {
            affected += Math.max(c, 0);
        }
        return affected;
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant.atOffset(ZoneOffset.UTC);
    }
}
