package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.donors.application.RecordDonationUseCase;
import ec.yawar.donors.application.UpdateDonorProfileUseCase;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import java.time.Duration;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * A profile save and a donation both change the donor row. The database serializes them: the consumer locks the donor
 * first, a save that read the old version and finds a newer one answers 412 and loses nothing, and whichever comes
 * second sees the other's result. The interleavings are forced with a transaction the test holds open, and the thread
 * that has to wait is recognized in {@code pg_stat_activity} by the statement it is stuck on; there are no sleeps.
 */
class DonationConsumerConcurrencyIT extends AbstractDonationIT {

    private static final Duration PATIENCE = Duration.ofSeconds(30);

    @Autowired PlatformTransactionManager transactions;
    @Autowired RecordDonationUseCase recordDonation;
    @Autowired UpdateDonorProfileUseCase updateProfile;

    @Test
    void aSaveThatReadTheOldVersionWaitsForTheDonationThenAnswers412AndLosesNothing() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();

        Future<Integer> save;
        try (var pool = Executors.newSingleThreadExecutor()) {
            save = new TransactionTemplate(transactions).execute(status -> {
                // The consumer's transaction: the row is locked and moved to version 2, not yet committed.
                recordDonation.execute(new DonorId(donor.id()), UUID.randomUUID(), today);
                Future<Integer> pending = pool.submit(() -> save(donor.sub(), 1,
                        "{\"birthDate\":\"1996-03-14\",\"sex\":\"MALE\",\"weightKg\":70}").andReturn().getResponse()
                        .getStatus());
                await().pollInterval(Duration.ofMillis(10)).atMost(PATIENCE).until(() -> stuckOn("UPDATE donor SET blood_type%"));
                assertThat(pending.isDone()).as("the save waits for the row").isFalse();
                return pending;
            });
            assertThat(save.get()).isEqualTo(412);
        }

        assertThat(version(donor.id())).isEqualTo(2);
        assertThat(jdbc.sql("SELECT weight IS NULL FROM donor WHERE id = ?").param(donor.id()).query(Boolean.class)
                .single()).isTrue();
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
        // With the version it read now, the save goes through.
        save(donor.sub(), 2, "{\"birthDate\":\"1996-03-14\",\"sex\":\"MALE\",\"weightKg\":70}")
                .andExpect(org.springframework.test.web.servlet.result.MockMvcResultMatchers.status().isOk());
    }

    @Test
    void aDonationThatArrivesWhileASaveIsInProgressSeesTheNewSex() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();

        Future<?> delivery;
        try (var pool = Executors.newSingleThreadExecutor()) {
            delivery = new TransactionTemplate(transactions).execute(status -> {
                // The save: the sex becomes FEMALE (version 2), not yet committed.
                updateProfile.execute(new UserId(donor.sub()), v -> true,
                        new ProfileData(LocalDate.of(1996, 3, 14), Sex.FEMALE, null, null, null, null));
                Future<?> pending = pool.submit(() -> deliver(donation(donor.id(), today)));
                await().pollInterval(Duration.ofMillis(10)).atMost(PATIENCE).until(() -> stuckOn("SELECT user_id, anonymized_at IS NOT NULL%"));
                assertThat(pending.isDone()).as("the consumer waits for the row").isFalse();
                return pending;
            });
            delivery.get();
        }

        // Read under the lock, after the save: four months, not three, and the version after the save's.
        assertThat(version(donor.id())).isEqualTo(3);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 3L);
        assertThat(payloadOf(snapshots(donor.id()).getLast(), "$.nextEligibleDate"))
                .isEqualTo(today.plusMonths(4).toString());
    }

    /**
     * Both statements are made to wait for the same row, in a known order, so the result is not left to the scheduler:
     * the test holds the donor row, starts the first call and waits until the database shows it blocked, then starts
     * the second and waits for it too. Releasing the row serves them in the order they queued.
     */
    private int raceHoldingTheRow(Registered donor, boolean saveFirst, LocalDate today) throws Exception {
        try (var pool = Executors.newFixedThreadPool(2)) {
            Callable<Integer> save = () -> save(donor.sub(), 1,
                    "{\"birthDate\":\"1996-03-14\",\"sex\":\"FEMALE\"}").andReturn().getResponse().getStatus();
            Callable<Integer> donation = () -> {
                deliver(donation(donor.id(), today));
                return 0;
            };
            String saveWaits = "UPDATE donor SET blood_type%";
            String donationWaits = "SELECT user_id, anonymized_at IS NOT NULL%";
            List<Future<Integer>> pending = new TransactionTemplate(transactions).execute(status -> {
                jdbc.sql("SELECT id FROM donor WHERE id = ? FOR NO KEY UPDATE").param(donor.id()).query().listOfRows();
                Future<Integer> first = pool.submit(saveFirst ? save : donation);
                await().pollInterval(Duration.ofMillis(10)).atMost(PATIENCE)
                        .until(() -> stuckOn(saveFirst ? saveWaits : donationWaits));
                Future<Integer> second = pool.submit(saveFirst ? donation : save);
                await().pollInterval(Duration.ofMillis(10)).atMost(PATIENCE)
                        .until(() -> stuckOn(saveFirst ? donationWaits : saveWaits));
                return List.of(first, second);
            });
            int saveStatus = pending.get(saveFirst ? 0 : 1).get();
            pending.get(saveFirst ? 1 : 0).get();
            return saveStatus;
        }
    }

    @Test
    void aSaveQueuedBeforeADonationIsAppliedAndTheDonationSeesTheNewSex() throws Exception {
        LocalDate today = eligibility.today();
        Registered donor = donor("MALE");

        int saveStatus = raceHoldingTheRow(donor, true, today);

        assertThat(saveStatus).isEqualTo(200);
        assertThat(sexOf(donor.id())).isEqualTo("FEMALE");
        assertNewestSnapshotIsTheStoredState(donor, today.plusMonths(4));
    }

    @Test
    void aDonationQueuedBeforeASaveMakesTheSaveAnswer412AndLeavesTheSexAlone() throws Exception {
        LocalDate today = eligibility.today();
        Registered donor = donor("MALE");

        int saveStatus = raceHoldingTheRow(donor, false, today);

        assertThat(saveStatus).isEqualTo(412);
        assertThat(sexOf(donor.id())).isEqualTo("MALE");
        assertNewestSnapshotIsTheStoredState(donor, today.plusMonths(3));
    }

    private String sexOf(UUID donor) {
        return jdbc.sql("SELECT sex FROM donor WHERE id = ?").param(donor).query(String.class).single();
    }

    /** One snapshot per version, and the newest says what is stored, at the version that is stored. */
    private void assertNewestSnapshotIsTheStoredState(Registered donor, LocalDate expected) {
        assertThat(stored(donor.id())).containsEntry("eligible", false)
                .containsEntry("next_eligible_date", java.sql.Date.valueOf(expected));
        List<Long> versions = snapshotVersions(donor.id());
        assertThat(versions).doesNotHaveDuplicates().isSorted();
        assertThat(versions.getLast()).isEqualTo(version(donor.id()));
        assertThat(payloadOf(snapshots(donor.id()).getLast(), "$.nextEligibleDate")).isEqualTo(expected.toString());
    }

    /** Some session is waiting for a lock on a statement that starts like this. */
    private boolean stuckOn(String statementStart) {
        return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND wait_event_type = 'Lock' AND query LIKE ?")
                .param(statementStart).query(Long.class).single() > 0;
    }
}
