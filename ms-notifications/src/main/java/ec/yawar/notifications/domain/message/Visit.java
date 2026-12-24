package ec.yawar.notifications.domain.message;

import java.time.Instant;
import java.time.LocalDate;

/**
 * When and where a donor is expected.
 *
 * @param date         local date (America/Guayaquil)
 * @param startsAt     null, like the two of the point, in the events from before YAW-396
 */
public record Visit(LocalDate date, Instant startsAt, String pointName, String pointAddress) {

    /** When it is too late to speak of it. Without the hour, when that day begins in Ecuador. */
    public Instant begins() {
        return startsAt != null ? startsAt : date.atStartOfDay(Texts.ECUADOR).toInstant();
    }
}
