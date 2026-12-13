package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.application.ReadingQueries.BucketPage;
import ec.yawar.coldchain.application.ReadingQueries.RawPage;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The readings of one fridge over a period. The period and the page are bounded so that one request cannot read the
 * whole hypertable: raw readings (several per second) for at most a day, the 5-minute aggregate for at most 31 days.
 * Without {@code to} the period ends now, without {@code from} it is the last hour.
 */
@Service
public class FridgeReadingsUseCase {

    public static final int MAX_PAGE_SIZE = 50;
    public static final Duration MAX_RAW_WINDOW = Duration.ofHours(24);
    public static final Duration MAX_AGGREGATE_WINDOW = Duration.ofDays(31);
    static final Duration DEFAULT_WINDOW = Duration.ofHours(1);
    /** The periods a query may name: the sensors did not exist before 2000 and nothing is measured after 2100. */
    static final Instant EARLIEST = Instant.parse("2000-01-01T00:00:00Z");
    static final Instant LATEST = Instant.parse("2100-01-01T00:00:00Z");

    /** The periods are asked for by the caller: a window that is not allowed is a problem of the request. */
    public static class InvalidReadingsQueryException extends RuntimeException {
        private final String field;

        public InvalidReadingsQueryException(String field) {
            super("invalid readings query: " + field);
            this.field = field;
        }

        public String field() {
            return field;
        }
    }

    public enum Resolution {
        RAW, FIVE_MINUTES
    }

    public record Period(Instant from, Instant to) {
    }

    private final FridgeRepository fridges;
    private final ReadingQueries queries;
    private final Clock clock;

    FridgeReadingsUseCase(FridgeRepository fridges, ReadingQueries queries, Clock clock) {
        this.fridges = fridges;
        this.queries = queries;
        this.clock = clock;
    }

    public Period period(Instant from, Instant to) {
        Instant end = to != null ? to : clock.instant();
        Instant start = from != null ? from : end.minus(DEFAULT_WINDOW);
        // A valid instant can still be one the database cannot take (the year 999999999): that is a 400, not a 500.
        if (start.isBefore(EARLIEST) || start.isAfter(LATEST)) {
            throw new InvalidReadingsQueryException("from");
        }
        if (end.isBefore(EARLIEST) || end.isAfter(LATEST)) {
            throw new InvalidReadingsQueryException("to");
        }
        if (!start.isBefore(end)) {
            throw new InvalidReadingsQueryException("from");
        }
        return new Period(start, end);
    }

    @Transactional(readOnly = true)
    public RawPage raw(UUID fridgeId, Instant from, Instant to, int page, int size) {
        Period period = period(from, to);
        if (Duration.between(period.from(), period.to()).compareTo(MAX_RAW_WINDOW) > 0) {
            throw new InvalidReadingsQueryException("to");
        }
        requireFridge(fridgeId);
        return queries.raw(fridgeId, period.from(), period.to(), page, Math.min(size, MAX_PAGE_SIZE));
    }

    @Transactional(readOnly = true)
    public BucketPage fiveMinute(UUID fridgeId, Instant from, Instant to, int page, int size) {
        Period period = period(from, to);
        if (Duration.between(period.from(), period.to()).compareTo(MAX_AGGREGATE_WINDOW) > 0) {
            throw new InvalidReadingsQueryException("to");
        }
        requireFridge(fridgeId);
        return queries.fiveMinute(fridgeId, period.from(), period.to(), page, Math.min(size, MAX_PAGE_SIZE));
    }

    private void requireFridge(UUID fridgeId) {
        if (fridges.find(fridgeId).isEmpty()) {
            throw new FridgeNotFoundException();
        }
    }
}
