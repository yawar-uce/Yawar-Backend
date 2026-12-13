package ec.yawar.donors;

import static ec.yawar.donors.domain.ConsentPurpose.COMMUNICATIONS;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;

import ec.yawar.donors.application.ChangeConsentUseCase;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

/** The consent change is one transaction: consent, donor version and outbox row move together or not at all. */
class ChangeConsentIT extends AbstractDonorsIT {

    private static final int PARALLEL = 8;

    @Autowired ChangeConsentUseCase changeConsent;
    @Autowired ConsentRepository consents;
    @Autowired DonorRepository donors;
    @MockitoSpyBean Outbox outbox;

    private final UserId user = new UserId(UUID.randomUUID());

    @Test
    void aRevocationThatCannotBeAnnouncedIsNotSaved() {
        DonorId donor = newDonor();
        changeConsent.execute(user, COMMUNICATIONS, true);
        doThrow(new IllegalStateException("outbox unavailable")).when(outbox).append(any());

        assertThatThrownBy(() -> changeConsent.execute(user, COMMUNICATIONS, false))
                .isInstanceOf(IllegalStateException.class);

        assertThat(consents.findByDonor(donor)).singleElement().matches(Consent::isActive);
        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(1);
    }

    @Test
    void thePublishedDateIsTheStoredOne() {
        DonorId donor = newDonor();
        changeConsent.execute(user, COMMUNICATIONS, true);

        changeConsent.execute(user, COMMUNICATIONS, false);

        String published = jdbc.sql("SELECT payload ->> 'revokedAt' FROM outbox WHERE aggregate_id = ? AND event_type = 'donors.consent.revoked'")
                .param(donor.toString()).query(String.class).single();
        Instant stored = consents.findByDonor(donor).getFirst().revokedAt();
        assertThat(Instant.parse(published)).isCloseTo(stored, within(1, ChronoUnit.MICROS));
    }

    @Test
    void parallelRevocationsChangeTheDonorOnce() throws Exception {
        DonorId donor = newDonor();
        changeConsent.execute(user, COMMUNICATIONS, true);

        List<Long> versions = inParallel(() -> changeConsent.execute(user, COMMUNICATIONS, false).donor().version());

        assertThat(versions).hasSize(PARALLEL).containsOnly(2L);
        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(2);
        // One grant, one revocation: the racing repeats added nothing.
        assertThat(count("outbox", "aggregate_id = ? AND event_type = 'donors.consent.revoked'", donor.toString()))
                .isEqualTo(1);
        assertThat(count("outbox", "aggregate_id = ?", donor.toString())).isEqualTo(2);
    }

    @Test
    void parallelGrantsChangeTheDonorOnce() throws Exception {
        DonorId donor = newDonor();

        List<Long> versions = inParallel(() -> changeConsent.execute(user, COMMUNICATIONS, true).donor().version());

        assertThat(versions).hasSize(PARALLEL).containsOnly(1L);
        assertThat(consents.findByDonor(donor)).singleElement().matches(Consent::isActive);
        assertThat(donors.findById(donor).orElseThrow().version()).isEqualTo(1);
        assertThat(count("outbox", "aggregate_id = ? AND event_type = 'donors.consent.granted'", donor.toString()))
                .isEqualTo(1);
    }

    private DonorId newDonor() {
        Donor donor = Donor.register(user);
        donors.insertIfAbsent(donor);
        return donor.id();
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
