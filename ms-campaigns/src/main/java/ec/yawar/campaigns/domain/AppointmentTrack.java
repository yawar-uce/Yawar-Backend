package ec.yawar.campaigns.domain;

import java.time.Instant;

/**
 * What this service follows of one appointment of an invited donor. Nothing yet.
 *
 * @param key      a keyed hash of the appointment: neither its id nor the donor is kept
 * @param bookedAt when it was first booked; null while no booking has arrived
 * @param version  the version of the appointment that gave it this state
 */
public record AppointmentTrack(String key, Instant bookedAt, long version, State state) {

    public enum State { UNKNOWN, BOOKED, CANCELLED, DONATED }

    public static AppointmentTrack unknown(String key) {
        return new AppointmentTrack(key, null, -1, null);
    }

    public AppointmentTrack booked(long eventVersion, Instant at) {
        return this;
    }

    public AppointmentTrack cancelled(long eventVersion) {
        return this;
    }

    public AppointmentTrack donated() {
        return this;
    }

    public boolean live() {
        return true;
    }
}
