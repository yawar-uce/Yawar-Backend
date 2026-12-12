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
import java.util.List;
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
                        + "preferred_channel = NULL, profile_complete = false, eligible = false, "
                        + "next_eligible_date = NULL, anonymized_at = ?, version = version + 1, updated_at = now() "
                        + "WHERE id = ?")
                .params(UUID.randomUUID(), utc(at), donor.value())
                .update();
        // The snapshots of the eligibility named the account (ADR-052); the account is gone, so they do not any more.
        // What a consumer already received is theirs to drop.
        jdbc.sql("UPDATE outbox SET payload = jsonb_set(payload, '{userId}', 'null'::jsonb) "
                        + "WHERE aggregate_id = ? AND event_type = 'donors.eligibility.changed' "
                        + "AND payload ->> 'userId' IS NOT NULL")
                .param(donor.value().toString())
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

    @Override
    public void requestKeycloakDeletion(UserId account, DonorId donor, Instant at) {
        // Asked again: due now, still pointing to the profile that was anonymized the first time.
        jdbc.sql("INSERT INTO pending_keycloak_deletion (user_id, donor_id, requested_at, next_attempt_at) "
                        + "VALUES (?, CAST(? AS UUID), ?, ?) ON CONFLICT (user_id) DO UPDATE SET "
                        + "donor_id = COALESCE(excluded.donor_id, pending_keycloak_deletion.donor_id), "
                        + "next_attempt_at = excluded.next_attempt_at")
                .params(account.value(), donor == null ? null : donor.value().toString(), utc(at), utc(at))
                .update();
    }

    @Override
    public boolean keycloakDeletionPending(UserId account) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM pending_keycloak_deletion WHERE user_id = ?)")
                .param(account.value())
                .query(Boolean.class)
                .single();
    }

    @Override
    public List<PendingKeycloakDeletion> claimKeycloakDeletions(UserId only, Instant now, int limit) {
        String account = only == null ? null : only.value().toString();
        // SKIP LOCKED and the later next_attempt_at: replicas running at once take different rows.
        return jdbc.sql("UPDATE pending_keycloak_deletion SET attempts = attempts + 1, next_attempt_at = "
                        + "CAST(? AS TIMESTAMPTZ) + LEAST(INTERVAL '1 hour', INTERVAL '30 seconds' * "
                        + "power(2, LEAST(attempts, 7))) WHERE user_id IN (SELECT user_id FROM pending_keycloak_deletion "
                        + "WHERE next_attempt_at <= ? AND (CAST(? AS UUID) IS NULL OR user_id = CAST(? AS UUID)) "
                        + "ORDER BY next_attempt_at LIMIT ? FOR UPDATE SKIP LOCKED) "
                        + "RETURNING user_id, donor_id, attempts")
                .params(utc(now), utc(now), account, account, limit)
                .query((rs, n) -> {
                    UUID donor = rs.getObject("donor_id", UUID.class);
                    return new PendingKeycloakDeletion(new UserId(rs.getObject("user_id", UUID.class)),
                            donor == null ? null : new DonorId(donor), rs.getInt("attempts"));
                })
                .list();
    }

    @Override
    public boolean completeKeycloakDeletion(UserId account) {
        return jdbc.sql("DELETE FROM pending_keycloak_deletion WHERE user_id = ?")
                .param(account.value())
                .update() == 1;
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
