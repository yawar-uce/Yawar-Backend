package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.AppointmentView;
import ec.yawar.appointments.application.port.out.AppointmentReadRepository;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import java.sql.ResultSet;
import java.sql.SQLException;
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
