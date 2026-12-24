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

    /** Red: not known yet. */
    public Instant begins() {
        return null;
    }
}
