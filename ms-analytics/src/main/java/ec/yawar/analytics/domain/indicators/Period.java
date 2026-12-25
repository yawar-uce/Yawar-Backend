package ec.yawar.analytics.domain.indicators;

import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;

/**
 * Local dates of the network (America/Guayaquil), both included. A week goes from Monday to Sunday.
 */
public record Period(LocalDate from, LocalDate to) {

    /** The time zone of the network. */
    public static final ZoneId ZONE = ZoneId.of("America/Guayaquil");

    /** The longest period that is answered. */
    public static final int MAX_DAYS = 366;

    /** What "without dates" means: the last 30 days up to today. */
    public static final int DEFAULT_DAYS = 30;

    /** Today in the network. */
    public static LocalDate today(Clock clock) {
        return LocalDate.EPOCH;
    }

    public static Period of(LocalDate from, LocalDate to, LocalDate today) {
        return new Period(from, to);
    }

    /** The first instant of the period. */
    public Instant start() {
        return Instant.EPOCH;
    }

    /** The first instant after the period. */
    public Instant end() {
        return Instant.EPOCH;
    }

    /** The Monday of every week that touches the period, the oldest first. */
    public List<LocalDate> weeks() {
        return List.of();
    }

    /** The Monday of the week of that date. */
    public static LocalDate weekOf(LocalDate date) {
        return date;
    }
}
