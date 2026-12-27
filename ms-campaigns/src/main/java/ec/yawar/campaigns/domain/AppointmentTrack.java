package ec.yawar.campaigns.domain;

import java.time.Instant;

/**
 * What this service follows of one appointment of an invited donor, built from the events of ms-appointments. They
 * arrive in any order and more than once, so every event leaves the same result wherever it falls: the first booking
 * is the earliest one, the state is the one of the highest version, and a donation is the end.
 *
 * @param key      a keyed hash of the appointment: neither its id nor the donor is kept
 * @param bookedAt when it was first booked; null while no booking has arrived
 * @param version  the version of the appointment that gave it this state
 */
public record AppointmentTrack(String key, Instant bookedAt, long version, State state) {

    public enum State { UNKNOWN, BOOKED, CANCELLED, DONATED }

    private static final long NOT_SEEN = -1;
    private static final long ENDED = Long.MAX_VALUE;

    public static AppointmentTrack unknown(String key) {
        return new AppointmentTrack(key, null, NOT_SEEN, State.UNKNOWN);
    }

    /**
     * A booking, or a move to another place, which books nothing again. For the same version the booking wins over
     * the cancellation: the two messages of a move carry the same one.
     */
    public AppointmentTrack booked(long eventVersion, Instant at) {
        Instant first = bookedAt == null || at.isBefore(bookedAt) ? at : bookedAt;
        boolean newer = state != State.DONATED && eventVersion >= version;
        return new AppointmentTrack(key, first, newer ? eventVersion : version, newer ? State.BOOKED : state);
    }

    /** Stub so that the tests of YAW-430 compile. */
    public AppointmentTrack booked(long eventVersion) {
        return this;
    }

    /** Stub so that the tests of YAW-430 compile. */
    public Long bookedVersion() {
        return null;
    }

    /** A cancellation that is not a move: the donor or the point gave the place back. */
    public AppointmentTrack cancelled(long eventVersion) {
        if (state == State.DONATED || eventVersion <= version) {
            return this;
        }
        return new AppointmentTrack(key, bookedAt, eventVersion, State.CANCELLED);
    }

    public AppointmentTrack donated() {
        return new AppointmentTrack(key, bookedAt, ENDED, State.DONATED);
    }

    /** Booked, and not given back: it counts once it is known when it was booked. */
    public boolean live() {
        return bookedAt != null && (state == State.BOOKED || state == State.DONATED);
    }
}
