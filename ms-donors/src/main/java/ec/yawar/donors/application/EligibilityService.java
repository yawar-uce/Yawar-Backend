package ec.yawar.donors.application;

import ec.yawar.donors.application.port.EligibilityStore;
import ec.yawar.donors.domain.DonorEligibility;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.EligibilityChanged;
import ec.yawar.donors.domain.MinimumIntervalPolicy;
import ec.yawar.donors.domain.Sex;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.time.LocalDate;
import java.time.Period;
import java.time.ZoneId;
import java.util.List;
import java.util.Optional;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Eligibility of the donor by time alone (RN-01, RF-11) and its publication as {@code donors.eligibility.changed}
 * (ADR-052).
 *
 * <p>The rule for every publication: the snapshot is read from the stored columns, in the transaction that changed
 * them and after the last change, and its version is the donor version. Every change to the snapshot moves the version
 * in that transaction, so one version never carries two snapshots and consumers can drop whatever is not newer.
 * Publishing never changes the version.
 */
@Service
public class EligibilityService {

    public static final String EVENT_TYPE = "donors.eligibility.changed";

    /** The local day RN-01 counts, as in ms-appointments. */
    static final ZoneId LOCAL_ZONE = ZoneId.of("America/Guayaquil");

    private final EligibilityStore store;
    private final Outbox outbox;
    private final Clock clock;
    private final MinimumIntervalPolicy policy;

    public EligibilityService(EligibilityStore store, Outbox outbox, Clock clock,
                              @Value("${yawar.donors.eligibility.min-interval.male:P3M}") Period male,
                              @Value("${yawar.donors.eligibility.min-interval.female:P4M}") Period female) {
        this.store = store;
        this.outbox = outbox;
        this.clock = clock;
        this.policy = new MinimumIntervalPolicy(male, female);
    }

    /** The current local date. */
    public LocalDate today() {
        return LocalDate.now(clock.withZone(LOCAL_ZONE));
    }

    public MinimumIntervalPolicy policy() {
        return policy;
    }

    /**
     * Appends the snapshot the donor has now to the outbox and remembers that it was published. Call it inside the
     * transaction that changed the donor, after the last change.
     */
    public void publish(DonorId donor) {
        publish(donor, today());
    }

    /** As {@link #publish(DonorId)}, with the local date the caller already decided on (one "today" per run). */
    public void publish(DonorId donor, LocalDate today) {
        EligibilityStore.Stored stored = store.find(donor).orElseThrow(DonorNotFoundException::new);
        EligibilityChanged event = EligibilityChanged.of(donor, stored.userId(), stored.eligibility(),
                stored.profileComplete(), today);
        outbox.append(OutboxMessage.event(EVENT_TYPE, "donor", donor.toString(), stored.version(), event));
        store.markPublished(donor, clock.instant());
    }

    /**
     * Recomputes the eligibility of a donor that has a donation, after something that feeds the rule changed (its sex)
     * and stores it without moving the version. The donor must be locked, and not be anonymized.
     *
     * @return true if the stored eligibility changed, so a snapshot is due
     */
    public boolean recalculate(DonorId donor, Sex sex) {
        Optional<LocalDate> last = store.lastDonationDate(donor);
        if (last.isEmpty()) {
            return false;
        }
        DonorEligibility current = store.find(donor).orElseThrow(DonorNotFoundException::new).eligibility();
        DonorEligibility computed = policy.evaluate(last.get(), sex, today());
        if (computed.equals(current)) {
            return false;
        }
        store.store(donor, computed);
        return true;
    }

    /** The date of the latest donation of the donor, for the data export (LOPDP). */
    public Optional<LocalDate> lastDonationDate(DonorId donor) {
        return store.lastDonationDate(donor);
    }

    /** The first date the donor may donate again while a deferral runs; null when eligible or none is left. */
    public LocalDate nextEligibleDate(DonorId donor) {
        return store.find(donor).map(s -> s.eligibility().publishedDate(today())).orElse(null);
    }

    /** One batch of the release job: ends the deferrals whose date has come and publishes each donor. */
    @Transactional
    public int releaseEndedDeferrals(LocalDate today, int limit) {
        List<DonorId> released = store.releaseDeferralsEndingOn(today, limit);
        released.forEach(donor -> publish(donor, today));
        return released.size();
    }

    /** One batch of the backfill: publishes, at its current version, the donors whose snapshot never was. */
    @Transactional
    public int publishUnpublished(LocalDate today, int limit) {
        List<DonorId> donors = store.claimUnpublished(limit);
        donors.forEach(donor -> publish(donor, today));
        return donors.size();
    }
}
