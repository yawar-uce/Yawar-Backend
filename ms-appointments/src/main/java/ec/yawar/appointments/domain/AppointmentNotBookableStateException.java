package ec.yawar.appointments.domain;

/** The appointment is not BOOKED, so it cannot be cancelled or rescheduled (409 appointment-not-bookable-state). */
public class AppointmentNotBookableStateException extends RuntimeException {

    public static final String ERROR_CODE = "appointment-not-bookable-state";

    private final AppointmentStatus status;

    public AppointmentNotBookableStateException(AppointmentId id, AppointmentStatus status) {
        super("appointment " + id + " is " + status + ", only a BOOKED appointment can change");
        this.status = status;
    }

    public String code() {
        return ERROR_CODE;
    }

    public AppointmentStatus status() {
        return status;
    }
}
