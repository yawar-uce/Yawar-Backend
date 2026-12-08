package ec.yawar.donors.domain;

import java.util.Objects;

/** Donor aggregate. Holds no name or email: identity data stays in Keycloak (LOPDP minimization). */
public record Donor(DonorId id, UserId userId, ProfileData profile, long version) {

    public Donor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(profile, "profile");
    }

    /** First profile of an account: empty, version 0. */
    public static Donor register(UserId userId) {
        return new Donor(DonorId.newId(), userId, ProfileData.empty(), 0);
    }

    public boolean profileComplete() {
        return profile.isComplete();
    }

    public BloodType bloodType() {
        return profile.bloodType();
    }

    public Donor withBloodType(BloodType type) {
        return new Donor(id, userId, profile.withBloodType(type), version);
    }

    /** Without the profile or the account: a donor that reaches a log leaks no personal data. */
    @Override
    public String toString() {
        return "Donor[id=" + id.value() + ", profileComplete=" + profileComplete() + ", version=" + version + "]";
    }
}
