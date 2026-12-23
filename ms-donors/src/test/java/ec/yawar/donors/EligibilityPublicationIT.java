package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import ec.yawar.donors.application.DeleteMyAccountUseCase;
import ec.yawar.donors.application.EligibilityService;
import ec.yawar.donors.application.GetOrCreateDonorUseCase;
import ec.yawar.donors.application.UpdateDonorProfileUseCase;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.RegistrationSource;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import ec.yawar.donors.infrastructure.scheduling.EligibilityPublicationJob;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.ResultActions;

/**
 * donors.eligibility.changed (ADR-052): every publication point writes exactly one snapshot, read from the stored
 * columns, in the transaction of the change, and the job releases ended deferrals and backfills the donors that never
 * had one. Each test uses its own donors and looks only at them: other classes share the database.
 */
class EligibilityPublicationIT extends AbstractDonorsIT {

    private static final String ME = "/api/v1/donors/me";
    private static final String EVENT = "donors.eligibility.changed";

    @Autowired EligibilityPublicationJob job;
    @Autowired EligibilityService eligibility;
    @Autowired UpdateDonorProfileUseCase updateProfile;
    @Autowired GetOrCreateDonorUseCase getOrCreate;
    @Autowired DeleteMyAccountUseCase deleteAccount;
    @Autowired DonorRepository donors;
    @Autowired DataSource dataSource;
    @MockitoSpyBean Outbox outbox;
    @MockitoBean IdentityAccounts identity;

    @Test
    void registrationPublishesTheFirstSnapshotOnceWithExactlyTheDocumentedFields() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk());

        var rows = snapshots(donor);

        assertThat(rows).hasSize(1);
        Map<String, Object> row = rows.getFirst();
        assertThat(row).containsEntry("aggregate_version", 0L).containsEntry("aggregate_type", "donor")
                .containsEntry("exchange", "yawar.events").containsEntry("routing_key", EVENT);
        String payload = (String) row.get("payload");
        assertThat(JsonPath.<Map<String, Object>>read(payload, "$").keySet())
                .containsExactlyInAnyOrder("donorId", "userId", "eligible", "nextEligibleDate", "profileComplete");
        assertThat(JsonPath.<String>read(payload, "$.donorId")).isEqualTo(donor.toString());
        assertThat(JsonPath.<String>read(payload, "$.userId")).isEqualTo(sub.toString());
        assertThat(JsonPath.<Boolean>read(payload, "$.eligible")).isTrue();
        assertThat(JsonPath.<Object>read(payload, "$.nextEligibleDate")).isNull();
        assertThat(JsonPath.<Boolean>read(payload, "$.profileComplete")).isFalse();
        assertThat(count("donor", "id = ? AND eligibility_published_at IS NOT NULL", donor)).isEqualTo(1);
    }

    @Test
    void aSaveThatChangesCompletenessPublishesInBothDirectionsAndOtherSavesDoNot() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);

        save(sub, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        save(sub, 1, """
                {"birthDate":"1996-03-14","sex":"MALE","weightKg":72.5}""").andExpect(status().isOk());
        save(sub, 2, """
                {"birthDate":"1996-03-14","weightKg":72.5}""").andExpect(status().isOk());

        var rows = snapshots(donor);
        assertThat(rows).extracting(r -> r.get("aggregate_version")).containsExactly(0L, 1L, 3L);
        assertThat(rows).extracting(r -> JsonPath.<Boolean>read((String) r.get("payload"), "$.profileComplete"))
                .containsExactly(false, true, false);
        // Each snapshot is the stored state of its own version, and no version carries two.
        assertThat(rows).extracting(r -> r.get("aggregate_version")).doesNotHaveDuplicates();
    }

    @Test
    void aNewSexMovesTheNextDonationDateAndPublishesOnlyWhenThatChangesTheSnapshot() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        LocalDate donated = eligibility.today().minusDays(10);
        lastDonation(donor, donated);

        save(sub, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        save(sub, 1, """
                {"birthDate":"1996-03-14","sex":"FEMALE"}""").andExpect(status().isOk());
        // Same sex again, a different weight: nothing to say about the eligibility.
        save(sub, 2, """
                {"birthDate":"1996-03-14","sex":"FEMALE","weightKg":60}""").andExpect(status().isOk());

        var rows = snapshots(donor);
        assertThat(rows).extracting(r -> r.get("aggregate_version")).containsExactly(0L, 1L, 2L);
        String male = (String) rows.get(1).get("payload");
        String female = (String) rows.get(2).get("payload");
        assertThat(JsonPath.<Boolean>read(male, "$.eligible")).isFalse();
        assertThat(JsonPath.<String>read(male, "$.nextEligibleDate")).isEqualTo(donated.plusMonths(3).toString());
        assertThat(JsonPath.<String>read(female, "$.nextEligibleDate")).isEqualTo(donated.plusMonths(4).toString());
        // The published snapshot is the stored one.
        assertThat(jdbc.sql("SELECT next_eligible_date FROM donor WHERE id = ?").param(donor)
                .query(LocalDate.class).single()).isEqualTo(donated.plusMonths(4));
    }

    @Test
    void aNewSexChangesNothingWithoutADonationOrWhenTheLastOneIsLongAgo() throws Exception {
        UUID withoutDonation = UUID.randomUUID();
        UUID first = register(withoutDonation);
        save(withoutDonation, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        save(withoutDonation, 1, """
                {"birthDate":"1996-03-14","sex":"FEMALE"}""").andExpect(status().isOk());

        UUID longAgo = UUID.randomUUID();
        UUID second = register(longAgo);
        lastDonation(second, eligibility.today().minusYears(2));
        save(longAgo, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        save(longAgo, 1, """
                {"birthDate":"1996-03-14","sex":"FEMALE"}""").andExpect(status().isOk());

        // Registration and the completed profile; the change of sex added nothing.
        assertThat(snapshots(first)).extracting(r -> r.get("aggregate_version")).containsExactly(0L, 1L);
        assertThat(snapshots(second)).extracting(r -> r.get("aggregate_version")).containsExactly(0L, 1L);
    }

    @Test
    void aSnapshotThatCannotBeWrittenRollsBackTheChangeThatCausedIt() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        long outboxBefore = outboxRows();
        doThrow(new IllegalStateException("outbox unavailable")).when(outbox)
                .append(argThat((OutboxMessage m) -> m != null && EVENT.equals(m.eventType())));

        assertThatThrownBy(() -> updateProfile.execute(new UserId(sub), v -> true,
                new ProfileData(LocalDate.of(1996, 3, 14), Sex.MALE, null, null, null, null)))
                .isInstanceOf(IllegalStateException.class);

        // Neither the profile, nor the ProfileCompleted written before the snapshot, nor a snapshot.
        assertThat(donors.findByUserId(new UserId(sub)).orElseThrow().version()).isZero();
        assertThat(outboxRows()).isEqualTo(outboxBefore);
        assertThat(snapshots(donor)).hasSize(1);

        UUID newcomer = UUID.randomUUID();
        assertThatThrownBy(() -> getOrCreate.execute(new UserId(newcomer), true, RegistrationSource.PASSWORD, false,
                Instant.now())).isInstanceOf(IllegalStateException.class);
        assertThat(count("donor", "user_id = ?", newcomer)).isZero();
        assertThat(outboxRows()).isEqualTo(outboxBefore);
    }

    /**
     * The final snapshot of the anonymization is appended in the transaction that anonymizes: when it cannot be
     * written, the donor keeps its profile, its account, its consents and its earlier snapshot (which still names the
     * account), and no deletion is remembered or requested of Keycloak.
     */
    @Test
    void aSnapshotThatCannotBeWrittenRollsBackTheAnonymization() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        save(sub, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        when(identity.mayBeDeleted(new UserId(sub))).thenReturn(true);
        long outboxBefore = outboxRows();
        long deletedBefore = jdbc.sql("SELECT count(*) FROM deleted_account").query(Long.class).single();
        long activeConsents = count("consent", "donor_id = ? AND revoked_at IS NULL", donor);
        Map<String, Object> rowBefore = jdbc.sql("SELECT user_id, version, birth_date, sex, profile_complete, eligible, "
                + "anonymized_at FROM donor WHERE id = ?").param(donor).query().singleRow();
        assertThat(activeConsents).isPositive();
        doThrow(new IllegalStateException("outbox unavailable")).when(outbox)
                .append(argThat((OutboxMessage m) -> m != null && EVENT.equals(m.eventType())));

        assertThatThrownBy(() -> deleteAccount.execute(new UserId(sub), "donor@example.test", "donor@example.test"))
                .isInstanceOf(IllegalStateException.class);

        assertThat(jdbc.sql("SELECT user_id, version, birth_date, sex, profile_complete, eligible, anonymized_at "
                + "FROM donor WHERE id = ?").param(donor).query().singleRow()).isEqualTo(rowBefore);
        assertThat(rowBefore).containsEntry("anonymized_at", null);
        assertThat(count("consent", "donor_id = ? AND revoked_at IS NULL", donor)).isEqualTo(activeConsents);
        assertThat(outboxRows()).isEqualTo(outboxBefore);
        assertThat(JsonPath.<String>read((String) snapshots(donor).getFirst().get("payload"), "$.userId"))
                .isEqualTo(sub.toString());
        assertThat(jdbc.sql("SELECT count(*) FROM deleted_account").query(Long.class).single()).isEqualTo(deletedBefore);
        assertThat(count("pending_keycloak_deletion", "user_id = ?", sub)).isZero();
    }

    @Test
    void theJobReleasesEveryDeferralThatHasEndedAndLeavesTheOthers() throws Exception {
        LocalDate today = eligibility.today();
        UUID endedYesterday = deferred(today.minusDays(1));
        UUID endsToday = deferred(today);
        UUID endsTomorrow = deferred(today.plusDays(1));
        long versionBefore = version(endedYesterday);

        job.run();

        for (UUID donor : List.of(endedYesterday, endsToday)) {
            var rows = snapshots(donor);
            assertThat(rows).hasSize(2);
            String released = (String) rows.getLast().get("payload");
            assertThat(rows.getLast().get("aggregate_version")).isEqualTo(versionBefore + 1);
            assertThat(JsonPath.<Boolean>read(released, "$.eligible")).isTrue();
            assertThat(JsonPath.<Object>read(released, "$.nextEligibleDate")).isNull();
            assertThat(stored(donor)).containsEntry("eligible", true).containsEntry("next_eligible_date", null)
                    .containsEntry("version", versionBefore + 1);
        }
        assertThat(version(endedYesterday)).isEqualTo(versionBefore + 1);
        assertThat(snapshots(endsTomorrow)).hasSize(1);
        assertThat(stored(endsTomorrow)).containsEntry("eligible", false).containsEntry("version", versionBefore)
                .containsEntry("next_eligible_date", java.sql.Date.valueOf(today.plusDays(1)));

        job.run();
        job.run(today.plusDays(1));

        assertThat(snapshots(endedYesterday)).hasSize(2);
        assertThat(snapshots(endsToday)).hasSize(2);
        // On the day after, the one that was left is released too, once.
        assertThat(snapshots(endsTomorrow)).hasSize(2);
        assertThat(snapshots(endsTomorrow).getLast().get("aggregate_version")).isEqualTo(versionBefore + 1);
    }

    @Test
    void theJobPublishesTheDonorsThatNeverHadASnapshotOnceAtTheirCurrentVersion() throws Exception {
        UUID plain = unpublished(0);
        UUID older = unpublished(7);
        UUID anonymized = unpublished(3);
        jdbc.sql("UPDATE donor SET anonymized_at = now(), eligible = false WHERE id = ?").param(anonymized).update();

        job.run();
        job.run();

        assertThat(snapshots(plain)).extracting(r -> r.get("aggregate_version")).containsExactly(0L);
        assertThat(snapshots(older)).extracting(r -> r.get("aggregate_version")).containsExactly(7L);
        assertThat(version(older)).isEqualTo(7);
        // The anonymized donor was never known to ms-appointments, and nobody can book as it.
        assertThat(snapshots(anonymized)).isEmpty();
        assertThat(count("donor", "id = ? AND eligibility_published_at IS NOT NULL", plain)).isEqualTo(1);
        String payload = (String) snapshots(older).getFirst().get("payload");
        assertThat(JsonPath.<String>read(payload, "$.userId")).isEqualTo(userOf(older).toString());
        assertThat(JsonPath.<Boolean>read(payload, "$.eligible")).isTrue();
    }

    /**
     * One replica at a time (P6): while another instance holds the advisory lock the run is skipped and publishes
     * nothing; once it lets go the next run takes the donor, once. (Two runs never publish a donor twice even without
     * this lock, because a row that the first run just published no longer matches for the second; the lock is there
     * so that replicas do not do the work twice, and this test is what pins it.)
     */
    @Test
    void aRunWhileAnotherInstanceHoldsTheAdvisoryLockIsSkippedAndTheNextRunPublishesOnce() throws Exception {
        UUID waiting = unpublished(0);

        try (Connection otherInstance = dataSource.getConnection()) {
            try (PreparedStatement lock = otherInstance.prepareStatement(
                    "SELECT pg_advisory_lock(hashtextextended(?, 0))")) {
                lock.setString(1, EligibilityPublicationJob.LOCK_NAME);
                lock.executeQuery().close();
            }
            try {
                EligibilityPublicationJob.Result skipped = job.run();

                assertThat(skipped.skipped()).isTrue();
                assertThat(skipped.released()).isZero();
                assertThat(skipped.backfilled()).isZero();
                assertThat(snapshots(waiting)).isEmpty();
            } finally {
                try (PreparedStatement unlock = otherInstance.prepareStatement(
                        "SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
                    unlock.setString(1, EligibilityPublicationJob.LOCK_NAME);
                    unlock.executeQuery().close();
                }
            }
        }

        assertThat(job.run().skipped()).isFalse();
        job.run();

        assertThat(snapshots(waiting)).hasSize(1);
    }

    /**
     * What SKIP LOCKED is for: a donor that a request or the consumer holds must not stop the run. The run goes on a
     * thread and is given 20 seconds (without SKIP LOCKED it waits for the row until the lock timeout and fails).
     */
    @Test
    void aDonorSomeoneElseHoldsIsSkippedAndPublishedByTheNextRun() throws Exception {
        UUID held = unpublished(0);
        UUID free = unpublished(0);

        try (ExecutorService pool = Executors.newSingleThreadExecutor();
                Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            try (PreparedStatement lock = other.prepareStatement("SELECT id FROM donor WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, held);
                lock.executeQuery().close();

                pool.submit(() -> job.run()).get(20, TimeUnit.SECONDS);

                assertThat(snapshots(free)).hasSize(1);
                assertThat(snapshots(held)).isEmpty();
            } finally {
                other.rollback();
            }
        }

        job.run();

        assertThat(snapshots(held)).hasSize(1);
        assertThat(snapshots(free)).hasSize(1);
    }

    @Test
    void theReleaseMovesTheVersionSoTheOldETagIsStaleOnce() throws Exception {
        UUID sub = UUID.randomUUID();
        UUID donor = register(sub);
        lastDonation(donor, eligibility.today().minusMonths(6));
        save(sub, 0, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isOk());
        jdbc.sql("UPDATE donor SET eligible = false, next_eligible_date = ? WHERE id = ?")
                .params(eligibility.today().minusDays(1), donor).update();

        job.run();

        save(sub, 1, """
                {"birthDate":"1996-03-14","sex":"MALE"}""").andExpect(status().isPreconditionFailed());
        mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andExpect(header().string("ETag", "\"2\""));
        save(sub, 2, """
                {"birthDate":"1996-03-14","sex":"MALE","weightKg":80}""").andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"3\""));
    }

    private UUID register(UUID sub) throws Exception {
        String body = mvc.perform(get(ME).with(donorToken(sub))).andExpect(status().isOk()).andReturn().getResponse()
                .getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    private ResultActions save(UUID sub, long version, String body) throws Exception {
        return mvc.perform(put(ME).with(donorToken(sub)).header(HttpHeaders.IF_MATCH, "\"" + version + "\"")
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    /** The snapshots of a donor, oldest version first. */
    private List<Map<String, Object>> snapshots(UUID donor) {
        return jdbc.sql("SELECT aggregate_version, aggregate_type, exchange, routing_key, payload::text AS payload "
                        + "FROM outbox WHERE aggregate_id = ? AND event_type = ? ORDER BY aggregate_version, created_at")
                .params(donor.toString(), EVENT).query().listOfRows();
    }

    private void lastDonation(UUID donor, LocalDate date) {
        jdbc.sql("INSERT INTO last_donation (donor_id, donation_date, donation_id) VALUES (?, ?, ?)")
                .params(donor, date, UUID.randomUUID()).update();
    }

    /** A registered donor whose deferral ends on {@code until}: it has its first snapshot already. */
    private UUID deferred(LocalDate until) throws Exception {
        UUID donor = register(UUID.randomUUID());
        jdbc.sql("UPDATE donor SET eligible = false, next_eligible_date = ? WHERE id = ?").params(until, donor).update();
        return donor;
    }

    /** A donor inserted without the use case, so that its snapshot was never published, at the given version. */
    private UUID unpublished(long version) {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));
        donors.insertIfAbsent(donor);
        jdbc.sql("UPDATE donor SET version = ? WHERE id = ?").params(version, donor.id().value()).update();
        return donor.id().value();
    }

    private UUID userOf(UUID donor) {
        return jdbc.sql("SELECT user_id FROM donor WHERE id = ?").param(donor).query(UUID.class).single();
    }

    private Map<String, Object> stored(UUID donor) {
        return jdbc.sql("SELECT eligible, next_eligible_date, version FROM donor WHERE id = ?").param(donor).query()
                .singleRow();
    }

    private long outboxRows() {
        return jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
    }

    private long version(UUID donor) {
        return jdbc.sql("SELECT version FROM donor WHERE id = ?").param(donor).query(Long.class).single();
    }
}
