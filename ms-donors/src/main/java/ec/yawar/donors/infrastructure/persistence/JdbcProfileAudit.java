package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcProfileAudit implements ProfileAudit {

    private final JdbcClient jdbc;
    private final BloodTypeCipher cipher;

    JdbcProfileAudit(JdbcClient jdbc, BloodTypeCipher cipher) {
        this.jdbc = jdbc;
        this.cipher = cipher;
    }

    @Override
    public void record(DonorId donor, UserId actor, List<ProfileChange> changes, Instant at) {
        for (ProfileChange change : changes) {
            String previous = change.previousValue();
            jdbc.sql("INSERT INTO profile_audit (id, donor_id, actor_user_id, field, previous_value, key_id, changed_at) "
                            + "VALUES (?, ?, ?, ?, ?, ?, ?)")
                    .params(UUID.randomUUID(), donor.value(), actor.value(), change.field(),
                            previous == null ? null : cipher.seal(donor, previous),
                            previous == null ? null : cipher.keyId(), OffsetDateTime.ofInstant(at, ZoneOffset.UTC))
                    .update();
        }
    }

    @Override
    public List<Entry> findByDonor(DonorId donor) {
        return jdbc.sql("SELECT actor_user_id, field, previous_value, key_id, changed_at FROM profile_audit "
                        + "WHERE donor_id = ? ORDER BY changed_at, field")
                .param(donor.value())
                .query((rs, n) -> {
                    byte[] sealed = rs.getBytes("previous_value");
                    return new Entry(new UserId(rs.getObject("actor_user_id", UUID.class)),
                            new ProfileChange(rs.getString("field"),
                                    sealed == null ? null : cipher.open(donor, sealed, rs.getString("key_id"))),
                            rs.getObject("changed_at", OffsetDateTime.class).toInstant());
                })
                .list();
    }
}
