package ec.yawar.analytics.domain.indicators;

import java.time.Clock;
import java.time.DayOfWeek;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.time.temporal.TemporalAdjusters;
import java.util.ArrayList;
import java.util.List;

/**
 * Local dates of the network (America/Guayaquil), both included. A week goes from Monday to Sunday.
 */
public record Period(LocalDate from, LocalDate to) {

    /** The time zone of the network. */
    public static final ZoneId ZONE = ZoneId.of("America/Guayaquil");

    /** The longest period that can be asked for. */
    public static final int MAX_DAYS = 366;

    /** What "without dates" means: the last 30 days up to today. */
    public static final int DEFAULT_DAYS = 30;

    public Period {
        if (to.isBefore(from)) {
            throw new InvalidPeriodException(InvalidPeriodException.Reason.INVERTED);
        }
    }

    /** Today in the network. */
    public static LocalDate today(Clock clock) {
        return LocalDate.ofInstant(clock.instant(), ZONE);
    }

    /**
     * The period that was asked for. Without {@code to}, up to today; without {@code from}, the 30 days that end in
     * {@code to}. A date after today is accepted: those days simply have no data.
     */
    public static Period of(LocalDate from, LocalDate to, LocalDate today) {
        LocalDate last = to != null ? to : today;
        LocalDate first = from != null ? from : last.minusDays(DEFAULT_DAYS - 1L);
        if (!last.isBefore(first) && ChronoUnit.DAYS.between(first, last) + 1 > MAX_DAYS) {
            throw new InvalidPeriodException(InvalidPeriodException.Reason.TOO_LONG);
        }
        return new Period(first, last);
    }

    /** The first instant of the period. */
    public Instant start() {
        return from.atStartOfDay(ZONE).toInstant();
    }

    /** The first instant after the period. */
    public Instant end() {
        return to.plusDays(1).atStartOfDay(ZONE).toInstant();
    }

    /** The Monday of every week that touches the period, the oldest first. */
    public List<LocalDate> weeks() {
        List<LocalDate> mondays = new ArrayList<>();
        for (LocalDate monday = weekOf(from); !monday.isAfter(to); monday = monday.plusWeeks(1)) {
            mondays.add(monday);
        }
        return mondays;
    }

    /** The Monday of the week of that date. */
    public static LocalDate weekOf(LocalDate date) {
        return date.with(TemporalAdjusters.previousOrSame(DayOfWeek.MONDAY));
    }
}
