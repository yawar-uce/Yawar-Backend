package ec.yawar.donors.domain;

import java.time.LocalDate;
import java.util.Objects;

/**
 * Whether a donor may donate, from time alone (RN-01, RF-11: no clinical criteria). When {@code eligible} is false,
 * {@code nextEligibleDate} is the first local date (America/Guayaquil) the donor may donate again; it is null for a
 * donor who can never donate, such as an anonymized one.
 */
public record DonorEligibility(boolean eligible, LocalDate nextEligibleDate) {

    public static final DonorEligibility ALWAYS_ELIGIBLE = new DonorEligibility(true, null);

    /** Nobody can donate as this donor: no date will ever lift it. */
    public static final DonorEligibility NEVER = new DonorEligibility(false, null);

    public DonorEligibility {
        if (eligible && nextEligibleDate != null) {
            throw new IllegalArgumentException("an eligible donor has no next eligible date");
        }
    }

    public static DonorEligibility deferredUntil(LocalDate date) {
        return new DonorEligibility(false, Objects.requireNonNull(date, "date"));
    }

    /**
     * @param earliest the first date the donor may donate again, null when there is no restriction
     * @param today    the current local date: a date that is today or earlier no longer defers anything
     */
    public static DonorEligibility of(LocalDate earliest, LocalDate today) {
        return earliest != null && earliest.isAfter(today) ? deferredUntil(earliest) : ALWAYS_ELIGIBLE;
    }

    /**
     * The date a consumer may rely on: the stored one only while it is still in the future. A date that has passed
     * does not lift a deferral by itself (the release job does, with a new snapshot), so it is not published.
     */
    public LocalDate publishedDate(LocalDate today) {
        return !eligible && nextEligibleDate != null && nextEligibleDate.isAfter(today) ? nextEligibleDate : null;
    }
}
