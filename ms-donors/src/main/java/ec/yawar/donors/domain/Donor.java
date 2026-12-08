package ec.yawar.donors.domain;

import java.util.Objects;

/** Donor aggregate. Holds no name or email: identity data stays in Keycloak (LOPDP minimization). */
public record Donor(DonorId id, UserId userId, BloodType bloodType, boolean profileComplete, long version) {

    public Donor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(userId, "userId");
    }

    /** First profile of an account: incomplete, no blood type yet, version 0. */
    public static Donor register(UserId userId) {
        return new Donor(DonorId.newId(), userId, null, false, 0);
    }

    public Donor withBloodType(BloodType type) {
        return new Donor(id, userId, type, profileComplete, version);
    }

    /** Without the blood type or the account: a donor that reaches a log leaks no personal data. */
    @Override
    public String toString() {
        return "Donor[id=" + id.value() + ", profileComplete=" + profileComplete + ", version=" + version + "]";
    }
}
