package ec.yawar.donors.application.port;

import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import java.util.Optional;

public interface DonorRepository {

    /** Inserts the donor unless the account already has one ({@code ON CONFLICT DO NOTHING}). */
    boolean insertIfAbsent(Donor donor);

    Optional<Donor> findByUserId(UserId userId);

    /** Saves the profile if the stored version is still {@code expectedVersion}; false when it is not. */
    boolean update(Donor donor, long expectedVersion);

    Optional<Donor> findById(DonorId id);

    /** Increments the version of an existing donor, for changes outside its own row, and returns the new one. */
    long bumpVersion(DonorId id);
}
