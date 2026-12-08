package ec.yawar.donors.infrastructure.persistence;

import ec.yawar.donors.application.port.AccountDeletion;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class JdbcAccountDeletion implements AccountDeletion {

    /** Actor of the audit rows the donor wrote: says "the account holder" without saying who that was. */
    private static final UUID NOBODY = new UUID(0, 0);

    private final JdbcClient jdbc;

    JdbcAccountDeletion(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Override
    public void lock(UserId account) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(?, 0))")
                .param("account:" + account.value())
                .query((rs, n) -> true)
                .single();
    }

    @Override
    public Optional<Instant> deletedAt(UserId account) {
        return jdbc.sql("SELECT deleted_at FROM deleted_account WHERE sub_hash = ?")
                .param(hash(account))
                .query((rs, n) -> rs.getObject("deleted_at", OffsetDateTime.class).toInstant())
                .optional();
    }

    @Override
    public void remember(UserId account, Instant at) {
        jdbc.sql("INSERT INTO deleted_account (sub_hash, deleted_at) VALUES (?, ?) "
                        + "ON CONFLICT (sub_hash) DO UPDATE "
                        + "SET deleted_at = GREATEST(deleted_account.deleted_at, excluded.deleted_at)")
                .params(hash(account), utc(at))
                .update();
    }

    @Override
    public void anonymize(DonorId donor, UserId account, Instant at) {
        // The donor row goes first. Changing user_id (a unique key) locks it against the foreign key checks of
        // concurrent inserts, which then see anonymized_at (JdbcBloodTypeCorrections.open).
        jdbc.sql("UPDATE donor SET user_id = ?, blood_type = NULL, blood_type_key_id = NULL, "
                        + "blood_type_confirmed_at = NULL, birth_date = NULL, sex = NULL, weight = NULL, "
                        + "preferred_point_id = NULL, phone = NULL, telegram_username = NULL, "
                        + "preferred_channel = NULL, profile_complete = false, anonymized_at = ?, "
                        + "version = version + 1, updated_at = now() WHERE id = ?")
                .params(UUID.randomUUID(), utc(at), donor.value())
                .update();
        // Which field changed and when stays (RNF-03), and so does the member of staff who did it.
        jdbc.sql("UPDATE profile_audit SET previous_value = NULL, key_id = NULL, "
                        + "actor_user_id = CASE WHEN actor_user_id = ? THEN ? ELSE actor_user_id END WHERE donor_id = ?")
                .params(account.value(), NOBODY, donor.value())
                .update();
        // Closed without a member of staff: there is no blood type left to review.
        jdbc.sql("UPDATE blood_type_correction SET resolved_at = ? WHERE donor_id = ? AND resolved_at IS NULL")
                .params(utc(at), donor.value())
                .update();
    }

    private static OffsetDateTime utc(Instant at) {
        return OffsetDateTime.ofInstant(at, ZoneOffset.UTC);
    }

    private static byte[] hash(UserId account) {
        try {
            return MessageDigest.getInstance("SHA-256")
                    .digest(account.value().toString().getBytes(StandardCharsets.UTF_8));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException("every JVM has SHA-256", e);
        }
    }
}
