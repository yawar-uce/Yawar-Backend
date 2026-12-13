package ec.yawar.appointments.domain;

/** The point is closed: it cannot be modified or booked (422 point-closed). */
public class PointClosedException extends RuntimeException {

    public PointClosedException(PointId pointId) {
        super("donation point " + pointId + " is closed");
    }
}
