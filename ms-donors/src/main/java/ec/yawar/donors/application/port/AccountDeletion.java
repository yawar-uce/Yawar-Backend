package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.time.Instant;
import java.util.List;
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

    /**
     * Keeps, in the transaction of the anonymization, that the Keycloak account is still to be deleted; due at once.
     *
     * @param donor the anonymized profile, null if the account had none
     */
    void requestKeycloakDeletion(UserId account, DonorId donor, Instant at);

    /** Whether the Keycloak account of a deleted account is still there: no profile is created for it meanwhile. */
    boolean keycloakDeletionPending(UserId account);

    /**
     * Takes up to {@code limit} due deletions for one attempt each. Nobody else gets them until a delay that grows
     * with every attempt (30 s doubling, one hour at most) has passed.
     *
     * @param only the one account to take, null for any
     */
    List<PendingKeycloakDeletion> claimKeycloakDeletions(UserId only, Instant now, int limit);

    /** Forgets the account. False if it was forgotten already. */
    boolean completeKeycloakDeletion(UserId account);

    /** @param attempt the number of the attempt claimed, starting at 1 */
    record PendingKeycloakDeletion(UserId account, DonorId donor, int attempt) {

        /** The subject stays out of logs. */
        @Override
        public String toString() {
            return "PendingKeycloakDeletion[attempt=" + attempt + "]";
        }
    }
}
