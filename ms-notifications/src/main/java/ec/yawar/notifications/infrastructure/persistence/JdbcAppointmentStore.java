package ec.yawar.notifications.infrastructure.persistence;

import ec.yawar.notifications.application.appointment.AppointmentStore;
import ec.yawar.notifications.domain.appointment.Appointment;
import ec.yawar.notifications.domain.message.Visit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
@Transactional(propagation = Propagation.MANDATORY)
class JdbcAppointmentStore implements AppointmentStore {

    private final JdbcClient jdbc;
    private final Clock clock;

    JdbcAppointmentStore(JdbcClient jdbc, Clock clock) {
        this.jdbc = jdbc;
        this.clock = clock;
    }

    @Override
    public Appointment find(UUID id, UUID donorId) {
        return jdbc.sql("SELECT * FROM appointment WHERE id = :id").param("id", id)
                .query(JdbcAppointmentStore::appointment).optional()
                .orElseGet(() -> Appointment.unknown(id, donorId));
    }

    @Override
    public List<Appointment> upcoming(UUID donorId, Instant now) {
        return jdbc.sql("SELECT * FROM appointment WHERE donor_id = :donor AND visit_date IS NOT NULL "
                        + "AND forget_after > :now ORDER BY forget_after, id")
                .param("donor", donorId).param("now", utc(now)).query(JdbcAppointmentStore::appointment).list();
    }

    @Override
    public void save(Appointment a) {
        Visit visit = a.visit();
        jdbc.sql("""
                INSERT INTO appointment (id, donor_id, version, visit_date, starts_at, point_name, point_address,
                                         remind_at, forget_after)
                VALUES (:id, :donor, :version, :date, :startsAt, :name, :address, :remindAt, :forgetAfter)
                ON CONFLICT (id) DO UPDATE SET version = EXCLUDED.version, visit_date = EXCLUDED.visit_date,
                    starts_at = EXCLUDED.starts_at, point_name = EXCLUDED.point_name,
                    point_address = EXCLUDED.point_address, remind_at = EXCLUDED.remind_at,
                    forget_after = EXCLUDED.forget_after""")
                .param("id", a.id()).param("donor", a.donorId()).param("version", a.version())
                .param("date", visit == null ? null : visit.date(), Types.DATE)
                .param("startsAt", visit == null ? null : utc(visit.startsAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("name", visit == null ? null : visit.pointName(), Types.VARCHAR)
                .param("address", visit == null ? null : visit.pointAddress(), Types.VARCHAR)
                .param("remindAt", utc(a.remindAt()), Types.TIMESTAMP_WITH_TIMEZONE)
                .param("forgetAfter", utc(visit == null ? clock.instant() : visit.begins())).update();
    }

    @Override
    public List<Appointment> due(Instant now, int limit) {
        return jdbc.sql("SELECT * FROM appointment WHERE remind_at <= :now ORDER BY remind_at LIMIT :limit")
                .param("now", utc(now)).param("limit", limit).query(JdbcAppointmentStore::appointment).list();
    }

    @Override
    public void forget(Instant before) {
        jdbc.sql("DELETE FROM appointment WHERE forget_after < :before").param("before", utc(before)).update();
    }

    @Override
    public void erase(UUID donorId) {
        jdbc.sql("DELETE FROM appointment WHERE donor_id = :donor").param("donor", donorId).update();
    }

    private static Appointment appointment(ResultSet rs, int row) throws SQLException {
        LocalDate date = rs.getObject("visit_date", LocalDate.class);
        Visit visit = date == null ? null : new Visit(date, instant(rs, "starts_at"), rs.getString("point_name"),
                rs.getString("point_address"));
        return new Appointment(rs.getObject("id", UUID.class), rs.getObject("donor_id", UUID.class),
                rs.getLong("version"), visit, instant(rs, "remind_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static OffsetDateTime utc(Instant instant) {
        return instant == null ? null : instant.atOffset(ZoneOffset.UTC);
    }
}
