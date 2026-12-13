package ec.yawar.appointments.infrastructure.persistence;

import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.annotation.Transactional;

@Repository
class JdbcEligibilityRepository implements EligibilityRepository {

    private static final String COLUMNS = "donor_id, user_id, eligible, next_date, profile_complete, aggregate_version";

    private final JdbcClient jdbc;

    JdbcEligibilityRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    @Transactional
    public boolean upsertIfNewer(Eligibility e) {
        Objects.requireNonNull(e, "eligibility");
        // The subject moves with the event: another donor's row that holds it loses it first, in this transaction,
        // but only when this event will be applied (an ignored old event must not take a subject away). Two events
        // racing for one subject may still collide on UNIQUE(user_id); the loser fails, is redelivered and then
        // clears the winner's row, so nothing stays in the dead-letter queue. An event without a subject (the donor
        // was anonymized) takes none away: the donor's own row just loses its subject below.
        if (e.userId() != null) {
            jdbc.sql("UPDATE eligibility SET user_id = NULL WHERE user_id = ? AND donor_id <> ? AND NOT EXISTS "
                            + "(SELECT 1 FROM eligibility own WHERE own.donor_id = ? AND own.aggregate_version >= ?)")
                    .params(e.userId(), e.donorId().value(), e.donorId().value(), e.aggregateVersion()).update();
        }
        // One statement: the WHERE of DO UPDATE runs under the row lock, so concurrent and redelivered events cannot
        // move the stored version backwards.
        return jdbc.sql("INSERT INTO eligibility (donor_id, user_id, eligible, next_date, profile_complete, "
                        + "aggregate_version) VALUES (?, ?, ?, ?, ?, ?) ON CONFLICT (donor_id) DO UPDATE SET "
                        + "user_id = EXCLUDED.user_id, eligible = EXCLUDED.eligible, next_date = EXCLUDED.next_date, "
                        + "profile_complete = EXCLUDED.profile_complete, "
                        + "aggregate_version = EXCLUDED.aggregate_version, updated_at = now() "
                        + "WHERE eligibility.aggregate_version < EXCLUDED.aggregate_version")
                .params(e.donorId().value(), e.userId(), e.eligible(), e.nextEligibleDate(), e.profileComplete(),
                        e.aggregateVersion())
                .update() == 1;
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Eligibility> findByUserId(String userId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM eligibility WHERE user_id = ?").param(userId)
                .query((rs, n) -> map(rs)).optional();
    }

    @Override
    @Transactional(readOnly = true)
    public Optional<Eligibility> findByDonorId(DonorId donorId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM eligibility WHERE donor_id = ?").param(donorId.value())
                .query((rs, n) -> map(rs)).optional();
    }

    private static Eligibility map(ResultSet rs) throws SQLException {
        return new Eligibility(new DonorId(rs.getObject("donor_id", UUID.class)), rs.getString("user_id"),
                rs.getBoolean("eligible"), rs.getObject("next_date", LocalDate.class),
                rs.getBoolean("profile_complete"), rs.getLong("aggregate_version"));
    }
}
