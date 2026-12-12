package ec.yawar.donors.application;

import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.EligibilityStore;
import ec.yawar.donors.domain.DonorEligibility;
import ec.yawar.donors.domain.DonorId;
import java.time.LocalDate;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Effect of {@code appointments.donation.recorded} on the donor (RN-01, ADR-052). It runs in the transaction of the
 * inbox insert, so a delivery that repeats never gets here.
 *
 * <p>The donor row is locked first, so a profile save and a donation are serialized: whichever comes second sees the
 * other's result (a save with the old version answers 412). The latest donation date wins ({@code GREATEST}), so two
 * donations recorded in either order leave the same row, and the older one changes nothing. The eligibility is then
 * recomputed from the stored sex and last date; only when it differs from the stored one is the version moved and a
 * snapshot published, so a donation that changes nothing publishes nothing. The donation of an anonymized donor is kept
 * (ADR-047: the history stays under the donor id) and announces nothing: nobody can book as that donor.
 */
@Service
public class RecordDonationUseCase {

    private final EligibilityStore store;
    private final DonorRepository donors;
    private final EligibilityService eligibility;

    public RecordDonationUseCase(EligibilityStore store, DonorRepository donors, EligibilityService eligibility) {
        this.store = store;
        this.donors = donors;
        this.eligibility = eligibility;
    }

    public enum Outcome {
        /** The eligibility changed: the version moved and a snapshot was published. */
        CHANGED,
        /** The donation was recorded and the recomputation gave what was stored: nothing published. */
        UNCHANGED,
        /** The donor is anonymized: the donation was recorded and nothing else. */
        ANONYMIZED
    }

    /**
     * @param date the local date of the donation, from the event
     * @throws DonorNotFoundException   if there is no such donor
     * @throws InvalidDonationException if the date lies in the future: it would defer the donor for good
     */
    @Transactional
    public Outcome execute(DonorId donor, UUID donationId, LocalDate date) {
        LocalDate today = eligibility.today();
        // One day of tolerance for the clocks of two services. A date that is further away cannot be undone later,
        // because the latest date wins.
        if (date.isAfter(today.plusDays(1))) {
            throw new InvalidDonationException();
        }
        EligibilityStore.Stored stored = store.lock(donor).orElseThrow(DonorNotFoundException::new);
        store.recordDonation(donor, date, donationId);
        if (stored.anonymized()) {
            return Outcome.ANONYMIZED;
        }
        LocalDate last = store.lastDonationDate(donor).orElseThrow();
        DonorEligibility computed = eligibility.policy().evaluate(last, stored.sex(), today);
        if (computed.equals(stored.eligibility())) {
            return Outcome.UNCHANGED;
        }
        store.store(donor, computed);
        donors.bumpVersion(donor);
        eligibility.publish(donor);
        return Outcome.CHANGED;
    }

    /** The donation is dated after tomorrow: the message cannot be right. */
    public static class InvalidDonationException extends RuntimeException {
    }
}
