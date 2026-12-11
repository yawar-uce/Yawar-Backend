package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.DonorEligibility;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/** What the eligibility of a donor needs from the database (RN-01, ADR-052). Calls join the caller's transaction. */
public interface EligibilityStore {

    /** The stored state of a donor, anonymized ones included. Lock the donor first when it is going to change. */
    Optional<Stored> find(DonorId donor);

    /**
     * Locks the donor row until the transaction ends ({@code FOR NO KEY UPDATE}, as the consent changes do) and returns
     * it as stored, anonymized included; empty when there is no such donor. Read under the lock: a change that waited
     * for it is already in the result.
     */
    Optional<Stored> lock(DonorId donor);

    /**
     * Records a donation: the latest date wins ({@code GREATEST}), so donations recorded in any order leave the same
     * result. The donor must exist; lock it first.
     */
    void recordDonation(DonorId donor, LocalDate date, UUID donationId);

    /** The date of the latest donation of the donor; empty if none was recorded. */
    Optional<LocalDate> lastDonationDate(DonorId donor);

    /**
     * Writes the eligibility columns of a donor that is not anonymized, without touching its version: the caller moves
     * the version once for everything it changes in the transaction.
     */
    void store(DonorId donor, DonorEligibility eligibility);

    /** Records that a snapshot of the donor reached the outbox. */
    void markPublished(DonorId donor, Instant at);

    /**
     * Ends the deferral of up to {@code limit} donors whose date is not after {@code today}: eligible, no date, version
     * incremented. A row another transaction holds is skipped ({@code FOR UPDATE SKIP LOCKED}).
     *
     * @return the donors released, in this transaction
     */
    List<DonorId> releaseDeferralsEndingOn(LocalDate today, int limit);

    /**
     * Locks up to {@code limit} donors that are not anonymized and never had a snapshot published, skipping rows another
     * transaction holds. They keep their version.
     */
    List<DonorId> claimUnpublished(int limit);

    /**
     * @param userId null when the donor is anonymized: the stored account link is then a random value that means
     *               nothing and is never published
     * @param sex    null when unknown or anonymized
     */
    record Stored(DonorId id, UserId userId, Sex sex, DonorEligibility eligibility, boolean profileComplete,
                  long version) {

        public boolean anonymized() {
            return userId == null;
        }

        /** The identifiers only: a donor that reaches a log leaks nothing else. */
        @Override
        public String toString() {
            return "Stored[id=" + id + ", version=" + version + "]";
        }
    }
}
