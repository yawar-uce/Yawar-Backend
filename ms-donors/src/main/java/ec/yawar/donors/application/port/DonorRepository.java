package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.Optional;

public interface DonorRepository {

    /** Inserts the donor unless the account already has one ({@code ON CONFLICT DO NOTHING}). */
    boolean insertIfAbsent(Donor donor);

    Optional<Donor> findByUserId(UserId userId);

    /** Saves the profile if the stored version is still {@code expectedVersion}; false when it is not. */
    boolean update(Donor donor, long expectedVersion);

    Optional<Donor> findById(DonorId id);

    /** Since when staff have confirmed the blood type; empty while unconfirmed. */
    Optional<Instant> bloodTypeConfirmedAt(DonorId id);

    /**
     * Locks the donor row until the transaction ends and returns its version; the donor must exist. Every consent
     * change (and later the anonymization) is one transaction that locks the donor first, then changes the consents,
     * then calls {@link #bumpVersion}: with that single order there is no deadlock and no grant/revoke race.
     */
    long lockForChange(DonorId id);

    /** Increments the version of an existing donor, for changes outside its own row, and returns the new one. */
    long bumpVersion(DonorId id);
}
