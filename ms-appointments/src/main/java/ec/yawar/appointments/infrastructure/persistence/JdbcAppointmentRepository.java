package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.Donation;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.SlotId;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcAppointmentRepository implements AppointmentRepository {

    private static final String COLUMNS = "id, donor_id, slot_id, point_id, starts_at, status, cancel_reason, version";

    private final JdbcClient jdbc;

    JdbcAppointmentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Appointment> findById(AppointmentId id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM appointment WHERE id = ?").param(id.value())
                .query((rs, n) -> map(rs)).optional();
    }

    // Not readOnly (PostgreSQL refuses row locks there). MANDATORY: outside a transaction the lock would be released
    // at once and protect nothing.
    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Appointment> findOwnedForUpdate(AppointmentId id, DonorId owner) {
        // Both columns in the WHERE: a foreign appointment matches nothing, so it is never locked by a stranger.
        return jdbc.sql("SELECT " + COLUMNS + " FROM appointment WHERE id = ? AND donor_id = ? FOR UPDATE")
                .params(id.value(), owner.value()).query((rs, n) -> map(rs)).optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public List<Appointment> lockFutureBookedOfPoint(PointId pointId) {
        // now() is the start of this transaction, the instant databaseNow() returns: "future" means the same here and
        // in Appointment.cancel. ORDER BY id makes two transactions that lock several rows take them in one order.
        return jdbc.sql("SELECT " + COLUMNS + " FROM appointment WHERE point_id = ? AND status = 'BOOKED' "
                        + "AND starts_at > now() ORDER BY id FOR UPDATE")
                .param(pointId.value()).query((rs, n) -> map(rs)).list();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockIdempotencyKey(DonorId donorId, String idempotencyKey) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(? || ':' || ?, 0))")
                .params(donorId.value().toString(), idempotencyKey).query().singleRow();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Appointment> findByIdempotencyKey(DonorId donorId, String idempotencyKey) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM appointment WHERE donor_id = ? AND idempotency_key = ?")
                .params(donorId.value(), idempotencyKey).query((rs, n) -> map(rs)).optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insert(Appointment appointment, String idempotencyKey) {
        int inserted;
        try {
            // The idempotency constraint is the arbiter: a parallel retry of the same request inserts nothing (and
            // does not abort the transaction); a violation of the RN-02 indexes raises below.
            inserted = jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                            + "idempotency_key, version) VALUES (?, ?, ?, ?, ?, ?, 'BOOKED', ?, 0) "
                            + "ON CONFLICT ON CONSTRAINT uq_appointment_idempotency DO NOTHING")
                    .params(appointment.getId().value(), appointment.getDonorId().value(),
                            appointment.getSlotId().value(), appointment.getPointId().value(),
                            appointment.getStartsAt().atOffset(ZoneOffset.UTC), appointment.getDate(),
                            idempotencyKey)
                    .update();
        } catch (DuplicateKeyException e) {
            throw new AlreadyBookedException(appointment.getDonorId());
        }
        if (inserted == 0) {
            throw new DuplicateIdempotencyKeyException(appointment.getDonorId());
        }
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Appointment update(Appointment a) {
        int updated;
        try {
            updated = jdbc.sql("UPDATE appointment SET slot_id = ?, point_id = ?, starts_at = ?, date = ?, "
                            + "status = ?, cancel_reason = ?, version = version + 1, updated_at = now() "
                            + "WHERE id = ? AND version = ?")
                    .params(a.getSlotId() == null ? null : a.getSlotId().value(), a.getPointId().value(),
                            a.getStartsAt().atOffset(ZoneOffset.UTC), a.getDate(), a.getStatus().name(),
                            a.getCancelReason() == null ? null : a.getCancelReason().name(), a.getId().value(),
                            a.getVersion())
                    .update();
        } catch (DuplicateKeyException e) {
            throw new AlreadyBookedException(a.getDonorId());
        }
        if (updated == 0) {
            throw new StaleAppointmentVersionException(a.getId());
        }
        return Appointment.restore(a.getId(), a.getDonorId(), a.getSlotId(), a.getPointId(), a.getStartsAt(),
                a.getStatus(), a.getCancelReason(), a.getVersion() + 1);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Optional<Appointment> findByIdForUpdate(AppointmentId id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM appointment WHERE id = ? FOR UPDATE").param(id.value())
                .query((rs, n) -> map(rs)).optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public Appointment complete(Appointment a) {
        Optional<Long> version = jdbc.sql("UPDATE appointment SET status = 'COMPLETED', version = version + 1, "
                        + "updated_at = now() WHERE id = ? AND status = 'BOOKED' RETURNING version")
                .param(a.getId().value()).query(Long.class).optional();
        long newVersion = version.orElseThrow(
                () -> new IllegalStateException("appointment " + a.getId() + " is not BOOKED any more"));
        return Appointment.restore(a.getId(), a.getDonorId(), a.getSlotId(), a.getPointId(), a.getStartsAt(),
                a.getStatus(), a.getCancelReason(), newVersion);
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void lockDonationKey(String idempotencyKey) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended('donation:' || ?, 0))")
                .param(idempotencyKey).query().singleRow();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Donation> findDonationByKey(String idempotencyKey) {
        return jdbc.sql("SELECT id, appointment_id, donor_id, point_id, donated_at, date, recorded_by "
                        + "FROM donation WHERE idempotency_key = ?")
                .param(idempotencyKey)
                .query((rs, n) -> new Donation(rs.getObject("id", UUID.class),
                        new AppointmentId(rs.getObject("appointment_id", UUID.class)),
                        new DonorId(rs.getObject("donor_id", UUID.class)),
                        new PointId(rs.getObject("point_id", UUID.class)),
                        rs.getObject("donated_at", OffsetDateTime.class).toInstant(),
                        rs.getObject("date", LocalDate.class), rs.getString("recorded_by")))
                .optional();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public void insertDonation(Donation d, String idempotencyKey) {
        jdbc.sql("INSERT INTO donation (id, appointment_id, donor_id, point_id, donated_at, date, recorded_by, "
                        + "idempotency_key) VALUES (?, ?, ?, ?, ?, ?, ?, ?)")
                .params(d.id(), d.appointmentId().value(), d.donorId().value(), d.pointId().value(),
                        d.donatedAt().atOffset(ZoneOffset.UTC), d.date(), d.recordedBy(), idempotencyKey)
                .update();
    }

    @Override
    @Transactional(propagation = Propagation.MANDATORY)
    public int markPastBookedAsNoShow(int limit) {
        return jdbc.sql("WITH batch AS (SELECT id FROM appointment WHERE status = 'BOOKED' "
                        + "AND date < (now() AT TIME ZONE 'America/Guayaquil')::date "
                        + "ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED) "
                        + "UPDATE appointment a SET status = 'NO_SHOW', version = a.version + 1, updated_at = now() "
                        + "FROM batch WHERE a.id = batch.id AND a.status = 'BOOKED'")
                .param(limit).update();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<LocalDate> lastDonationDate(DonorId donorId) {
        // An aggregate always returns one row, null when the donor has no donation.
        List<LocalDate> latest = jdbc.sql("SELECT max(date) FROM donation WHERE donor_id = ?")
                .param(donorId.value()).query((rs, n) -> rs.getObject(1, LocalDate.class)).list();
        return Optional.ofNullable(latest.get(0));
    }

    private static Appointment map(ResultSet rs) throws SQLException {
        UUID slot = rs.getObject("slot_id", UUID.class);
        String reason = rs.getString("cancel_reason");
        return Appointment.restore(new AppointmentId(rs.getObject("id", UUID.class)),
                new DonorId(rs.getObject("donor_id", UUID.class)), slot == null ? null : new SlotId(slot),
                new PointId(rs.getObject("point_id", UUID.class)),
                rs.getObject("starts_at", OffsetDateTime.class).toInstant(),
                AppointmentStatus.valueOf(rs.getString("status")),
                reason == null ? null : CancelReason.valueOf(reason), rs.getLong("version"));
    }
}
