package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.BloodTypeCorrections;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcBloodTypeCorrections implements BloodTypeCorrections {

    private final JdbcClient jdbc;

    JdbcBloodTypeCorrections(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void open(DonorId donor, Instant at) {
        // The row lock waits for a deletion in progress, and then finds no donor to open a request for.
        jdbc.sql("INSERT INTO blood_type_correction (id, donor_id, requested_at) "
                        + "SELECT ?, id, ? FROM donor WHERE id = ? AND anonymized_at IS NULL FOR KEY SHARE "
                        + "ON CONFLICT (donor_id) WHERE resolved_at IS NULL DO NOTHING")
                .params(UUID.randomUUID(), OffsetDateTime.ofInstant(at, ZoneOffset.UTC), donor.value())
                .update();
    }

    @Override
    public void resolve(DonorId donor, UserId staff, Instant at) {
        jdbc.sql("UPDATE blood_type_correction SET resolved_at = ?, resolved_by = ? "
                        + "WHERE donor_id = ? AND resolved_at IS NULL")
                .params(OffsetDateTime.ofInstant(at, ZoneOffset.UTC), staff.value(), donor.value())
                .update();
    }

    @Override
    public List<Request> findByDonor(DonorId donor) {
        // resolved_by is left out on purpose: the donor never learns which member of staff answered.
        return jdbc.sql("SELECT requested_at, resolved_at FROM blood_type_correction WHERE donor_id = ? "
                        + "ORDER BY requested_at, id")
                .param(donor.value())
                .query((rs, n) -> {
                    OffsetDateTime resolved = rs.getObject("resolved_at", OffsetDateTime.class);
                    return new Request(rs.getObject("requested_at", OffsetDateTime.class).toInstant(),
                            resolved == null ? null : resolved.toInstant());
                })
                .list();
    }

    @Override
    public List<Pending> findOpen(int limit) {
        return jdbc.sql("SELECT donor_id, requested_at FROM blood_type_correction WHERE resolved_at IS NULL "
                        + "ORDER BY requested_at LIMIT ?")
                .param(limit)
                .query((rs, n) -> new Pending(new DonorId(rs.getObject("donor_id", UUID.class)),
                        rs.getObject("requested_at", OffsetDateTime.class).toInstant()))
                .list();
    }
}
