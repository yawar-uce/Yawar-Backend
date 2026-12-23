package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.AppointmentId;

/** No such appointment (404 appointment-not-found). */
public class AppointmentNotFoundException extends RuntimeException {

    public static final String CODE = "appointment-not-found";

    public AppointmentNotFoundException(AppointmentId id) {
        super("appointment " + id + " not found");
    }

    public String code() {
        return CODE;
    }
}
