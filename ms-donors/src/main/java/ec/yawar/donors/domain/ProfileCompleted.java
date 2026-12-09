package ec.yawar.donors.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Event: the donor completed the mandatory fields. Names of the fields only, never their values (LOPDP). */
public record ProfileCompleted(UUID donorId, List<String> completedFields, Instant completedAt) {

    /** The fields that were missing before the change that completed the profile. */
    public static ProfileCompleted of(Donor before, Instant at) {
        return new ProfileCompleted(before.id().value(), before.profile().missingFields(), at);
    }
}
