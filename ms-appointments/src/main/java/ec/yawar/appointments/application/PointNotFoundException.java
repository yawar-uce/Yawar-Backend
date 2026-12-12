package ec.yawar.appointments.application;

import ec.yawar.appointments.domain.PointId;

/** No point with that id, or the caller may not see it (a donor never learns that a closed point exists). */
public class PointNotFoundException extends RuntimeException {

    public PointNotFoundException(PointId id) {
        super("donation point " + id + " not found");
    }
}
