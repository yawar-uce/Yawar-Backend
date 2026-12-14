package ec.yawar.appointments.domain;

/**
 * The donor already has an active appointment, or an appointment that day (RN-02): 409 already-booked. Raised from
 * the unique violation of the partial indexes, never from a check-then-insert.
 */
public class AlreadyBookedException extends RuntimeException {

    public static final String ERROR_CODE = "already-booked";

    public AlreadyBookedException(DonorId donorId) {
        super("donor " + donorId + " already has an active appointment or one on that day");
    }

    public String code() {
        return ERROR_CODE;
    }
}
