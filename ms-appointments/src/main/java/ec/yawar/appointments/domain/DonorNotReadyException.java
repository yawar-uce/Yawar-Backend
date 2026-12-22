package ec.yawar.appointments.domain;

/**
 * No eligibility row for the caller yet: the first {@code EligibilityChanged} of the donor has not arrived
 * (409 donor-not-ready, {@code Retry-After: 5}). The caller can try again shortly.
 */
public class DonorNotReadyException extends RuntimeException {

    public static final String ERROR_CODE = "donor-not-ready";

    public DonorNotReadyException() {
        super("the donor profile is not available for booking yet");
    }

    public String code() {
        return ERROR_CODE;
    }
}
