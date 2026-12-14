package ec.yawar.appointments.domain;

/** The appointment belongs to another donor (403 not-owner; T01 resource ownership). */
public class NotOwnerException extends RuntimeException {

    public static final String ERROR_CODE = "not-owner";

    public NotOwnerException(AppointmentId id) {
        super("appointment " + id + " does not belong to the caller");
    }

    public String code() {
        return ERROR_CODE;
    }
}
