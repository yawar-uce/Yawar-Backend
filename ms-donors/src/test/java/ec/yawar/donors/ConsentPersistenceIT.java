package ec.yawar.donors;

import static ec.yawar.donors.domain.ConsentPurpose.COMMUNICATIONS;
import static ec.yawar.donors.domain.ConsentPurpose.DATA_PROCESSING;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.LongStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** Granting and revoking consents on real PostgreSQL: uq_consent_active arbitrates, revoked rows stay (LOPDP). */
class ConsentPersistenceIT extends AbstractDonorsIT {

    private static final int PARALLEL = 20;
    private static final Instant GRANTED = Instant.parse("2026-12-01T10:00:00Z");
    private static final Instant REVOKED = GRANTED.plusSeconds(60);
    private static final Instant GRANTED_AGAIN = REVOKED.plusSeconds(60);

    @Autowired ConsentRepository consents;
    @Autowired DonorRepository donors;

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
        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).isFalse();
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));

        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).isTrue();
        assertThat(consents.revokeActive(donor, COMMUNICATIONS, GRANTED_AGAIN)).isFalse();

        assertThat(consents.findByDonor(donor)).containsExactly(communications("2026-1", GRANTED).revoke(REVOKED));
    }

    @Test
    void revokingOnePurposeLeavesTheOtherAndOtherDonorsActive() {
        DonorId donor = newDonor();
        DonorId other = newDonor();
        Consent processing = Consent.grant(DATA_PROCESSING, "2026-1", GRANTED);
        consents.grantIfAbsent(donor, processing);
        consents.grantIfAbsent(donor, communications("2026-1", GRANTED));
        consents.grantIfAbsent(other, communications("2026-1", GRANTED));

        assertThat(consents.revokeActive(donor, COMMUNICATIONS, REVOKED)).isTrue();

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

        List<Boolean> results = inParallel(() -> consents.revokeActive(donor, COMMUNICATIONS, REVOKED));

        assertThat(results).containsOnlyOnce(true).hasSize(PARALLEL);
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
