package ec.yawar.appointments.domain;

import java.time.LocalDate;
import java.util.Optional;

/**
 * Whether a donor may donate on a given local date, from the eligibility read model. This is the contract that
 * ms-donors must honour when it computes {@code eligible} and {@code nextEligibleDate} (YAW-43). With {@code today}
 * the current local date (America/Guayaquil) and {@code on} the local date of the slot:
 *
 * <ol>
 *   <li>{@code eligible = true}: the donor may book any date. A {@code nextEligibleDate} sent along is ignored.</li>
 *   <li>{@code eligible = false} and {@code nextEligibleDate} after {@code today}: the donor is waiting for a date
 *       and may book ahead. The slot is accepted when {@code on >= nextEligibleDate}; otherwise it is rejected with
 *       not-eligible carrying that date (HU-03 Sc3).</li>
 *   <li>{@code eligible = false} and {@code nextEligibleDate} null, today or in the past: the donor is deferred for
 *       another reason, and a date that has passed does not lift the deferral. Always rejected with not-eligible and
 *       no date.</li>
 * </ol>
 *
 * <p>So the producer lifts a deferral by sending a new event with {@code eligible = true}, never by letting a date
 * pass. Stateless.
 */
public final class EligibilitySpecification {

    /** Why the donor may not donate on the date. {@code nextEligibleDate} may be null. */
    public record Rejection(LocalDate nextEligibleDate) {
    }

    public boolean isSatisfiedBy(Eligibility eligibility, LocalDate on, LocalDate today) {
        return rejection(eligibility, on, today).isEmpty();
    }

    public Optional<Rejection> rejection(Eligibility eligibility, LocalDate on, LocalDate today) {
        if (eligibility.eligible()) {
            return Optional.empty();
        }
        LocalDate next = eligibility.nextEligibleDate();
        if (next == null || !next.isAfter(today)) {
            return Optional.of(new Rejection(null));
        }
        return on.isBefore(next) ? Optional.of(new Rejection(next)) : Optional.empty();
    }

    /** @throws NotEligibleException with the next date (when known) when the donor may not donate on {@code on} */
    public void requireSatisfiedBy(Eligibility eligibility, LocalDate on, LocalDate today) {
        rejection(eligibility, on, today).ifPresent(r -> {
            throw new NotEligibleException(r.nextEligibleDate());
        });
    }
}
