package ec.yawar.appointments.domain;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Read model of a donor's eligibility, fed only by {@code EligibilityChanged} events of ms-donors (C-05); this
 * service never asks ms-donors. {@code userId} is the Keycloak subject, the link between a token and a donor; it is
 * null on a stored row whose subject moved to another donor (that donor cannot book until a newer event of its own
 * brings a subject again) and on the event of an anonymized donor, which carries none (nobody can book as that
 * donor). {@code nextEligibleDate} is a local date (America/Guayaquil) and may be null;
 * {@link EligibilitySpecification} defines what both fields mean together.
 * The aggregate version of the source orders the events: an older or equal one never replaces a stored row.
 */
public record Eligibility(DonorId donorId, String userId, boolean eligible, LocalDate nextEligibleDate,
        boolean profileComplete, long aggregateVersion) {

    public Eligibility {
        Objects.requireNonNull(donorId, "donorId");
        if (userId != null && userId.isBlank()) {
            throw new IllegalArgumentException("userId must not be blank");
        }
        if (aggregateVersion < 0) {
            throw new IllegalArgumentException("aggregateVersion must not be negative");
        }
    }

    /** True when this event is strictly newer than the stored one, so it must replace it. */
    public boolean replaces(Eligibility stored) {
        return stored == null || aggregateVersion > stored.aggregateVersion;
    }
}
