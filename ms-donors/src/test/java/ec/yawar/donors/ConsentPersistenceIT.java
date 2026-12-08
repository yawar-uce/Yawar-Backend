package ec.yawar.donors;

import static ec.yawar.donors.domain.ConsentPurpose.COMMUNICATIONS;
import static ec.yawar.donors.domain.ConsentPurpose.DATA_PROCESSING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.InvalidDataAccessApiUsageException;
import org.springframework.transaction.support.TransactionTemplate;

/** Granting and revoking consents on real PostgreSQL: uq_consent_active arbitrates, revoked rows stay (LOPDP). */
class ConsentPersistenceIT extends AbstractDonorsIT {

    private static final int PARALLEL = 20;
    private static final Instant GRANTED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant REVOKED = GRANTED.plusSeconds(60);
    private static final Instant GRANTED_AGAIN = REVOKED.plusSeconds(60);

    @Autowired ConsentRepository consents;
    @Autowired DonorRepository donors;
    @Autowired TransactionTemplate transaction;

    @Test
    void aConsentIsGrantedOnlyWhenNoneIsActive() {
        DonorId donor = newDonor();

        assertThat(consents.grantIfAbsent(donor, communications("2026-1", GRANTED))).isTrue();
        assertThat(consents.grantIfAbsent(donor, communications("2026-2", GRANTED_AGAIN))).isFalse();

        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED));
    }

    @Test
    void grantingAfterARevocationAddsARowAndKeepsTheRevokedOne() {
        DonorId donor = newDonor();
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));
        consents.revokeActive(donor, COMMUNICATIONS, REVOKED);

        assertThat(consents.grantIfAbsent(donor, communications("2026-2", GRANTED_AGAIN))).isTrue();

        assertThat(consents.findByDonor(donor)).containsExactly(
                communications("2026-1", GRANTED).revoke(REVOKED), communications("2026-2", GRANTED_AGAIN));
    }

    @Test
    void onlyAnActiveConsentIsRevokedAndTheFirstDateStays() {
        DonorId donor = newDonor();
        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).isEmpty();
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));

        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).contains(REVOKED);
        assertThat(consents.revokeActive(donor, COMMUNICATIONS, GRANTED_AGAIN)).isEmpty();

        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED).revoke(REVOKED));
    }

    @Test
    void aRevocationDatedBeforeTheGrantStoresTheGrantDate() {
        DonorId donor = newDonor();
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));

        assertThat(consents.revokeActive(donor, COMMUNICATIONS, GRANTED.minusSeconds(60))).contains(GRANTED);

        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED).revoke(GRANTED));
    }

    @Test
    void aRevokedConsentCannotBeGranted() {
        DonorId donor = newDonor();
        Consent revoked = communications("2026-1", GRANTED).revoke(REVOKED);

        // @Repository exception translation wraps the IllegalArgumentException of the adapter.
        assertThatThrownBy(() -> consents.grantIfAbsent(donor, revoked))
                .isInstanceOf(InvalidDataAccessApiUsageException.class)
                .hasCauseInstanceOf(IllegalArgumentException.class);

        assertThat(consents.findByDonor(donor)).isEmpty();
    }

    @Test
    void aRevocationWaitsForAnUncommittedGrantAndThenRevokesIt() throws Exception {
        DonorId donor = newDonor();

        try (ExecutorService pool = Executors.newSingleThreadExecutor()) {
            Future<Optional<Instant>> revocation = transaction.execute(granting -> {
                donors.lockForChange(donor);
                consents.grantIfAbsent(donor, communications("2026-1", GRANTED));
                Future<Optional<Instant>> other = pool.submit(() -> transaction.execute(revoking -> {
                    donors.lockForChange(donor);
                    Optional<Instant> revokedAt = consents.revokeActive(donor, COMMUNICATIONS, REVOKED);
                    donors.bumpVersion(donor);
                    return revokedAt;
                }));
                // Same thread, so that pg_backend_pid() is the session of this transaction.
                await().pollInSameThread().until(() -> jdbc.sql("SELECT count(*) FROM pg_locks "
                                + "WHERE NOT granted AND pg_backend_pid() = ANY(pg_blocking_pids(pid))")
                        .query(Long.class).single() == 1);
                assertThat(other).isNotDone();
                donors.bumpVersion(donor);
                return other;
            });

            assertThat(revocation.get(10, TimeUnit.SECONDS)).contains(REVOKED);
        }
        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED).revoke(REVOKED));
        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(2);
    }

    @Test
    void revokingOnePurposeLeavesTheOtherAndOtherDonorsActive() {
        DonorId donor = newDonor();
        DonorId other = newDonor();
        Consent processing = Consent.grant(DATA_PROCESSING, "2026-1", GRANTED);
        consents.grantIfAbsent(donor, processing);
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));
        consents.grantIfAbsent(other, communications("2026-1", GRANTED));

        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).contains(REVOKED);

        assertThat(consents.findByDonor(donor))
                .containsExactlyInAnyOrder(processing, communications("2026-1", GRANTED).revoke(REVOKED));
        assertThat(consents.findByDonor(other)).containsExactly(communications("2026-1", GRANTED));
    }

    @Test
    void parallelGrantsOfOnePurposeCreateOneConsent() throws Exception {
        DonorId donor = newDonor();

        List<Boolean> results = inParallel(() -> consents.grantIfAbsent(donor, communications("2026-1", GRANTED)));

        assertThat(results).containsOnlyOnce(true).hasSize(PARALLEL);
        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED));
    }

    @Test
    void parallelRevocationsOfOnePurposeRevokeItOnce() throws Exception {
        DonorId donor = newDonor();
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));

        List<Optional<Instant>> results = inParallel(() -> consents.revokeActive(donor, COMMUNICATIONS, REVOKED));

        assertThat(results).containsOnlyOnce(Optional.of(REVOKED)).hasSize(PARALLEL);
        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED).revoke(REVOKED));
    }

    @Test
    void bumpingTheVersionReturnsTheNewOne() {
        DonorId donor = newDonor();

        assertThat(donors.bumpVersion(donor)).isEqualTo(1);
        assertThat(donors.bumpVersion(donor)).isEqualTo(2);

        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(2);
    }

    @Test
    void parallelVersionBumpsLoseNone() throws Exception {
        DonorId donor = newDonor();

        List<Long> versions = inParallel(() -> donors.bumpVersion(donor));

        assertThat(versions)
                .containsExactlyInAnyOrderElementsOf(LongStream.rangeClosed(1, PARALLEL).boxed().toList());
        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(PARALLEL);
    }

    private DonorId newDonor() {
        Donor donor = Donor.register(new UserId(UUID.randomUUID()));
        donors.insertIfAbsent(donor);
        return donor.id();
    }

    private static Consent communications(String policyVersion, Instant at) {
        return Consent.grant(COMMUNICATIONS, policyVersion, at);
    }

    private static <T> List<T> inParallel(Callable<T> call) throws Exception {
        CountDownLatch start = new CountDownLatch(1);
        List<Future<T>> futures = new ArrayList<>();
        List<T> results = new ArrayList<>();
        try (ExecutorService pool = Executors.newFixedThreadPool(PARALLEL)) {
            for (int i = 0; i < PARALLEL; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return call.call();
                }));
            }
            start.countDown();
            for (Future<T> future : futures) {
                results.add(future.get());
            }
        }
        return results;
    }
}
