package ec.yawar.appointments.domain;

import java.time.LocalDate;

/**
 * The donor may not donate on the requested date (422 not-eligible). {@code nextEligibleDate} is the first day they
 * can book for, or null when no date is known (the answer then carries no date).
 */
public class NotEligibleException extends RuntimeException {

    public static final String ERROR_CODE = "not-eligible";

    private final LocalDate nextEligibleDate;

    public NotEligibleException(LocalDate nextEligibleDate) {
        super(nextEligibleDate == null ? "donor is not eligible"
                : "donor is not eligible before " + nextEligibleDate);
        this.nextEligibleDate = nextEligibleDate;
    }

    public String code() {
        return ERROR_CODE;
    }

    /** First local date (America/Guayaquil) the donor can book for; may be null. */
    public LocalDate nextEligibleDate() {
        return nextEligibleDate;
    }
}
