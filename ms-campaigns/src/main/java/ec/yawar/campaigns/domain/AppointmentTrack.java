package ec.yawar.campaigns.domain;

/**
 * What this service follows of one appointment of an invited donor, built from the events of ms-appointments. They
 * arrive in any order and more than once, so every event leaves the same result wherever it falls: the first booking
 * is the one of the lowest version, the state is the one of the highest version, and a donation is the end. No instant
 * is kept: next to the ledger, which names the donor, it would say who the appointment belongs to.
 *
 * @param key           a keyed hash of the appointment: its id is not kept
 * @param bookedVersion the version of its earliest booking seen; null while no booking has arrived
 * @param version       the version of the appointment that gave it this state
 */
public record AppointmentTrack(String key, Long bookedVersion, long version, State state) {

    public enum State { UNKNOWN, BOOKED, CANCELLED, DONATED }

    /**
     * The {@code bookedVersion} of an appointment whose booking was decided before the versions were kept: lower than
     * any real one, so no booking that arrives later decides it again.
     */
    public static final long DECIDED_BEFORE = Long.MIN_VALUE;

    private static final long NOT_SEEN = -1;
    private static final long ENDED = Long.MAX_VALUE;

    public static AppointmentTrack unknown(String key) {
        return new AppointmentTrack(key, null, NOT_SEEN, State.UNKNOWN);
    }

    /**
     * A booking, or a move to another place, which books nothing again. For the same version the booking wins over
     * the cancellation: the two messages of a move carry the same one.
     */
    public AppointmentTrack booked(long eventVersion) {
        Long first = bookedVersion == null || eventVersion < bookedVersion ? Long.valueOf(eventVersion) : bookedVersion;
        boolean newer = state != State.DONATED && eventVersion >= version;
        return new AppointmentTrack(key, first, newer ? eventVersion : version, newer ? State.BOOKED : state);
    }

    /** A cancellation that is not a move: the donor or the point gave the place back. */
    public AppointmentTrack cancelled(long eventVersion) {
        if (state == State.DONATED || eventVersion <= version) {
            return this;
        }
        return new AppointmentTrack(key, bookedVersion, eventVersion, State.CANCELLED);
    }

    public AppointmentTrack donated() {
        return new AppointmentTrack(key, bookedVersion, ENDED, State.DONATED);
    }

    /** Booked, and not given back: it counts once its booking is known. */
    public boolean live() {
        return bookedVersion != null && (state == State.BOOKED || state == State.DONATED);
    }
}
