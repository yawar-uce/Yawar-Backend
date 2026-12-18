package ec.yawar.donors.domain;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Event donors.eligibility.changed: a snapshot of the eligibility of a donor, which ms-appointments keeps as its
 * projection (ADR-048, ADR-052). It is the envelope's {@code aggregateVersion} (the donor version) that orders
 * snapshots, so one version never carries two different snapshots.
 *
 * <p>{@code userId} is the opaque Keycloak subject, the single documented exception to "no Keycloak user id in events"
 * (ADR-052): ms-appointments needs it to map a token to a donor without calling this service. It is null after the
 * donor was anonymized. All fields are always written, null included.
 *
 * @param nextEligibleDate set only when {@code eligible} is false and the date is after today (local)
 */
public record EligibilityChanged(UUID donorId, UUID userId, boolean eligible, LocalDate nextEligibleDate,
                                 boolean profileComplete) {

    /** Never prints {@code userId}: an event that reaches a log or an assertion message leaks no Keycloak subject. */
    @Override
    public String toString() {
        return "EligibilityChanged[donorId=" + donorId + ", eligible=" + eligible + ", nextEligibleDate="
                + nextEligibleDate + ", profileComplete=" + profileComplete + "]";
    }

    /** @param userId null for an anonymized donor */
    public static EligibilityChanged of(DonorId donor, UserId userId, DonorEligibility eligibility,
                                        boolean profileComplete, LocalDate today) {
        return new EligibilityChanged(donor.value(), userId == null ? null : userId.value(), eligibility.eligible(),
                eligibility.publishedDate(today), profileComplete);
    }
}
