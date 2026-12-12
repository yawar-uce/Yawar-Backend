package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.AppointmentView;
import ec.yawar.appointments.application.port.out.AppointmentReadRepository;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcAppointmentReadRepository implements AppointmentReadRepository {

    private static final String SELECT = "SELECT a.id, a.slot_id, a.point_id, p.name, p.address, a.starts_at, "
            + "a.status, a.cancel_reason, a.version FROM appointment a JOIN donation_point p ON p.id = a.point_id ";

    private final JdbcClient jdbc;

    JdbcAppointmentReadRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public List<AppointmentView> findByDonor(DonorId donorId, int limit, long offset) {
        return jdbc.sql(SELECT + "WHERE a.donor_id = ? ORDER BY a.starts_at DESC, a.id DESC LIMIT ? OFFSET ?")
                .params(donorId.value(), limit, offset).query((rs, n) -> map(rs)).list();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<AppointmentView> findByIdAndDonor(AppointmentId id, DonorId donorId) {
        return jdbc.sql(SELECT + "WHERE a.id = ? AND a.donor_id = ?").params(id.value(), donorId.value())
                .query((rs, n) -> map(rs)).optional();
    }

    @Override
    @Transactional(readOnly = true)
    public List<IntakeRow> findIntakeRows(PointId pointId, LocalDate date, int limit, long offset) {
        return jdbc.sql("SELECT a.id, a.donor_id, a.starts_at, a.status, e.donor_id AS e_donor, e.eligible, "
                        + "e.next_date, e.profile_complete, e.aggregate_version, d.id AS donation_id, "
                        + "(now() AT TIME ZONE 'America/Guayaquil')::date AS today, "
                        + "(SELECT max(dn.date) FROM donation dn WHERE dn.donor_id = a.donor_id) AS last_donation "
                        + "FROM appointment a LEFT JOIN eligibility e ON e.donor_id = a.donor_id "
                        + "LEFT JOIN donation d ON d.appointment_id = a.id "
                        + "WHERE a.point_id = ? AND a.date = ? AND a.status <> 'CANCELLED' "
                        + "ORDER BY a.starts_at, a.id LIMIT ? OFFSET ?")
                .params(pointId.value(), date, limit, offset).query((rs, n) -> {
                    DonorId donor = new DonorId(rs.getObject("donor_id", UUID.class));
                    Eligibility eligibility = rs.getObject("e_donor", UUID.class) == null ? null
                            : new Eligibility(donor, null, rs.getBoolean("eligible"),
                                    rs.getObject("next_date", LocalDate.class), rs.getBoolean("profile_complete"),
                                    rs.getLong("aggregate_version"));
                    return new IntakeRow(new AppointmentId(rs.getObject("id", UUID.class)), donor,
                            rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                            AppointmentStatus.valueOf(rs.getString("status")), eligibility,
                            rs.getObject("donation_id", UUID.class), rs.getObject("today", LocalDate.class),
                            rs.getObject("last_donation", LocalDate.class));
                }).list();
    }

    @Override
    @Transactional(readOnly = true)
    public LocalDate databaseToday() {
        return jdbc.sql("SELECT (now() AT TIME ZONE 'America/Guayaquil')::date").query(LocalDate.class).single();
    }

    private static AppointmentView map(ResultSet rs) throws SQLException {
        UUID slot = rs.getObject("slot_id", UUID.class);
        String reason = rs.getString("cancel_reason");
        return new AppointmentView(new AppointmentId(rs.getObject("id", UUID.class)),
                slot == null ? null : new SlotId(slot), new PointId(rs.getObject("point_id", UUID.class)),
                rs.getString("name"), rs.getString("address"),
                rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                AppointmentStatus.valueOf(rs.getString("status")), reason == null ? null : CancelReason.valueOf(reason),
                rs.getLong("version"));
    }
}
