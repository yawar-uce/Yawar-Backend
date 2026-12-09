package ec.yawar.donors.domain;

import java.util.Objects;

/** Donor aggregate. Holds no name or email: identity data stays in Keycloak (LOPDP minimization). */
public record Donor(DonorId id, UserId userId, ProfileData profile, long version, boolean bloodTypeConfirmed) {

    public Donor {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(userId, "userId");
        Objects.requireNonNull(profile, "profile");
        if (bloodTypeConfirmed && profile.bloodType() == null) {
            throw new IllegalArgumentException("there is no blood type to confirm");
        }
    }

    /** A donor whose blood type staff have not confirmed. */
    public Donor(DonorId id, UserId userId, ProfileData profile, long version) {
        this(id, userId, profile, version, false);
    }

    /**
     * The next version with the profile the donor sends. A confirmed blood type is read-only for them: leaving it out
     * keeps it and another value is rejected.
     */
    public Donor edit(ProfileData requested) {
        ProfileData next = requested;
        if (bloodTypeConfirmed) {
            if (requested.bloodType() != null && requested.bloodType() != bloodType()) {
                throw new BloodTypeConfirmedException();
            }
            next = requested.withBloodType(bloodType());
        }
        return new Donor(id, userId, next, version + 1, bloodTypeConfirmed);
    }

    /** The next version with the blood type staff determined (RN-10). */
    public Donor confirmBloodType(BloodType type) {
        Objects.requireNonNull(type, "type");
        return new Donor(id, userId, profile.withBloodType(type), version + 1, true);
    }

    /** This donor after a change outside its own data, such as a consent, which also moves the version. */
    public Donor atVersion(long newVersion) {
        return new Donor(id, userId, profile, newVersion, bloodTypeConfirmed);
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
        return new Donor(id, userId, profile.withBloodType(type), version, bloodTypeConfirmed);
    }

    /** Without the profile or the account: a donor that reaches a log leaks no personal data. */
    @Override
    public String toString() {
        return "Donor[id=" + id.value() + ", profileComplete=" + profileComplete() + ", version=" + version + "]";
    }
}
