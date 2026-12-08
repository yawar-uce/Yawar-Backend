package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.Optional;

/** What deleting an account by anonymization needs from the database (ADR-047). */
public interface AccountDeletion {

    /**
     * Until the transaction ends, no other transaction deletes this account or creates its first profile. Needed
     * because an account without a profile has no row to lock.
     */
    void lock(UserId account);

    /** When the account was last deleted; empty if never. */
    Optional<Instant> deletedAt(UserId account);

    /** Remembers the deletion, keeping the latest time. Only a hash of the account is stored. */
    void remember(UserId account, Instant at);

    /**
     * Removes the personal and health data of the donor and its link to the account, increments the version, strips the
     * values and the donor's own identity from the audit and closes the open correction request. The donor id and the
     * donation history stay. Lock the donor first ({@link DonorRepository#lockForChange}).
     */
    void anonymize(DonorId donor, UserId account, Instant at);
}
