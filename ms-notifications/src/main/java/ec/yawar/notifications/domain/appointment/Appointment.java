package ec.yawar.notifications.domain.appointment;

import ec.yawar.notifications.domain.message.Texts;
import ec.yawar.notifications.domain.message.Visit;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.util.UUID;

/**
 * An appointment as far as its reminder needs it. The events of ms-appointments can arrive in any order: the highest
 * version wins, and a donation ends it for good.
 *
 * @param visit    null when there is nothing to go to: not booked yet, cancelled or already donated
 * @param remindAt null when no reminder has to go out
 */
public record Appointment(UUID id, UUID donorId, long version, Visit visit, Instant remindAt) {

    private static final long NOT_SEEN = -1;
    private static final long ENDED = Long.MAX_VALUE;
    /** For an event without the hour (before YAW-396): the morning of the day before. */
    private static final LocalTime MORNING = LocalTime.of(9, 0);

    public static Appointment unknown(UUID id, UUID donorId) {
        return new Appointment(id, donorId, NOT_SEEN, null, null);
    }

    public boolean active() {
        return visit != null;
    }

    /** @param bookedAt when the donor chose it: with less than {@code lead} left, the confirmation is reminder enough */
    public Appointment booked(long newVersion, Visit newVisit, Instant bookedAt, Duration lead) {
        if (newVersion <= version) {
            return this;
        }
        Instant at = newVisit.startsAt() != null ? newVisit.startsAt().minus(lead)
                : newVisit.date().minusDays(1).atTime(MORNING).atZone(Texts.ECUADOR).toInstant();
        return new Appointment(id, donorId, newVersion, newVisit, at.isAfter(bookedAt) ? at : null);
    }

    public Appointment cancelled(long newVersion) {
        return newVersion <= version ? this : new Appointment(id, donorId, newVersion, null, null);
    }

    public Appointment donated() {
        return new Appointment(id, donorId, ENDED, null, null);
    }

    public Appointment reminded() {
        return new Appointment(id, donorId, version, visit, null);
    }
}
