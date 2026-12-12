package ec.yawar.appointments.application.port.out;

import ec.yawar.appointments.domain.PointId;

/** The point was changed by someone else since it was read (optimistic locking; the API answers 412). */
public class StalePointVersionException extends RuntimeException {

    public StalePointVersionException(PointId pointId) {
        super("donation point " + pointId + " was modified concurrently");
    }
}
