package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.EligibilityStore;
import ec.yawar.donors.domain.DonorEligibility;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcEligibilityStore implements EligibilityStore {

    private final JdbcClient jdbc;

    JdbcEligibilityStore(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public Optional<Stored> find(DonorId donor) {
        return read(donor, "");
    }

    @Override
    public Optional<Stored> lock(DonorId donor) {
        return read(donor, " FOR NO KEY UPDATE");
    }

    private Optional<Stored> read(DonorId donor, String lock) {
        return jdbc.sql("SELECT user_id, anonymized_at IS NOT NULL AS anonymized, sex, eligible, next_eligible_date, "
                        + "profile_complete, version FROM donor WHERE id = ?" + lock)
                .param(donor.value())
                .query((rs, n) -> {
                    String sex = rs.getString("sex");
                    return new Stored(donor,
                            // The link of an anonymized donor is a random value: never published.
                            rs.getBoolean("anonymized") ? null : new UserId(rs.getObject("user_id", UUID.class)),
                            sex == null ? null : Sex.valueOf(sex),
                            new DonorEligibility(rs.getBoolean("eligible"),
                                    rs.getObject("next_eligible_date", LocalDate.class)),
                            rs.getBoolean("profile_complete"), rs.getLong("version"));
                })
                .optional();
    }

    @Override
    public void recordDonation(DonorId donor, LocalDate date, UUID donationId) {
        // The latest date wins and keeps its own donation id; an older donation changes nothing.
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, donation_id) VALUES (?, ?, ?) "
                        + "ON CONFLICT (donor_id) DO UPDATE SET "
                        + "donation_id = CASE WHEN EXCLUDED.donation_date > last_donation.donation_date "
                        + "THEN EXCLUDED.donation_id ELSE last_donation.donation_id END, "
                        + "donation_date = GREATEST(last_donation.donation_date, EXCLUDED.donation_date)")
                .params(donor.value(), date, donationId)
                .update();
    }

    @Override
    public Optional<LocalDate> lastDonationDate(DonorId donor) {
        return jdbc.sql("SELECT donation_date FROM last_donation WHERE donor_id = ?")
                .param(donor.value())
                .query((rs, n) -> rs.getObject("donation_date", LocalDate.class))
                .optional();
    }

    @Override
    public void store(DonorId donor, DonorEligibility eligibility) {
        jdbc.sql("UPDATE donor SET eligible = ?, next_eligible_date = ?, updated_at = now() "
                        + "WHERE id = ? AND anonymized_at IS NULL")
                .params(eligibility.eligible(), eligibility.nextEligibleDate(), donor.value())
                .update();
    }

    @Override
    public void markPublished(DonorId donor, Instant at) {
        jdbc.sql("UPDATE donor SET eligibility_published_at = ? WHERE id = ?")
                .params(OffsetDateTime.ofInstant(at, ZoneOffset.UTC), donor.value())
                .update();
    }

    @Override
    public List<DonorId> releaseDeferralsEndingOn(LocalDate today, int limit) {
        return jdbc.sql("UPDATE donor SET eligible = true, next_eligible_date = NULL, version = version + 1, "
                        + "updated_at = now() WHERE id IN (SELECT id FROM donor WHERE eligible = false "
                        + "AND anonymized_at IS NULL AND next_eligible_date <= ? "
                        + "ORDER BY next_eligible_date, id LIMIT ? FOR UPDATE SKIP LOCKED) RETURNING id")
                .params(today, limit)
                .query((rs, n) -> new DonorId(rs.getObject("id", UUID.class)))
                .list();
    }

    @Override
    public List<DonorId> claimUnpublished(int limit) {
        return jdbc.sql("SELECT id FROM donor WHERE eligibility_published_at IS NULL AND anonymized_at IS NULL "
                        + "ORDER BY id LIMIT ? FOR UPDATE SKIP LOCKED")
                .param(limit)
                .query((rs, n) -> new DonorId(rs.getObject("id", UUID.class)))
                .list();
    }
}
