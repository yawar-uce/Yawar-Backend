package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.FridgeDashboard.ExcursionPage;
import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.FridgePage;
import ec.yawar.coldchain.application.FridgeDashboard.FridgeSummary;
import ec.yawar.coldchain.application.FridgeDashboard.Overview;
import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.application.FridgeErrors.InvalidExcursionsQueryException;
import ec.yawar.coldchain.domain.ExcursionStatus;
import ec.yawar.coldchain.domain.FridgeStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

/**
 * The fridges as the dashboard shows them (YAW-244): status, last reading and open excursion. Read-only, one
 * statement per call, and no query touches the readings table: the last reading comes from
 * {@code fridge_last_reading}. There is no per-site ownership: the documents give logistics staff the whole cold chain
 * (the role is checked at the API Gateway and in SecurityConfig).
 */
@Service
public class FridgeDashboardUseCase {

    public static final int MAX_PAGE_SIZE = 50;

    /** The history covers a month unless asked otherwise, and never more than a year at a time. */
    public static final Duration DEFAULT_HISTORY = Duration.ofDays(30);
    public static final Duration MAX_HISTORY = Duration.ofDays(366);

    /** The period of a history query: the excursions that started in {@code [from, to)}. */
    public record Period(Instant from, Instant to) {
    }

    private final FridgeDashboard dashboard;
    private final FridgeRepository fridges;
    private final DashboardSettings settings;
    private final Clock clock;

    FridgeDashboardUseCase(FridgeDashboard dashboard, FridgeRepository fridges, DashboardSettings settings, Clock clock) {
        this.dashboard = dashboard;
        this.fridges = fridges;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * The transaction of a page is opened here, so the isolation is set here: the adapter's own {@code @Transactional}
     * would only join this one (propagation REQUIRED ignores the isolation of the inner annotation). REPEATABLE READ
     * gives the count and the page the same snapshot.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public FridgePage list(FridgeStatus status, int page, int size) {
        return dashboard.list(status, page, Math.min(size, MAX_PAGE_SIZE), freshness());
    }

    @Transactional(readOnly = true)
    public FridgeSummary detail(UUID id) {
        return dashboard.find(id, freshness()).orElseThrow(FridgeNotFoundException::new);
    }

    @Transactional(readOnly = true)
    public Overview overview() {
        return dashboard.overview(freshness());
    }

    /**
     * The excursions of a fridge, newest first. Without {@code to} the period ends now, without {@code from} it starts
     * 30 days before {@code to}; it is at most 366 days, so one request cannot read the whole table. Read-only
     * REPEATABLE READ, opened here like in {@link #list}: the total and the page share a snapshot.
     */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExcursionPage excursions(UUID fridgeId, ExcursionStatus status, Instant from, Instant to, int page, int size) {
        Period period = period(from, to);
        if (fridges.find(fridgeId).isEmpty()) {
            throw new FridgeNotFoundException();
        }
        return dashboard.excursions(fridgeId, status, period.from(), period.to(), page, Math.min(size, MAX_PAGE_SIZE),
                clock.instant());
    }

    public Period period(Instant from, Instant to) {
        Instant end = to != null ? to : clock.instant();
        Instant start = from != null ? from : end.minus(DEFAULT_HISTORY);
        // A valid instant can still be one the database cannot take (the year 999999999): that is a 400, not a 500.
        if (start.isBefore(FridgeReadingsUseCase.EARLIEST) || start.isAfter(FridgeReadingsUseCase.LATEST)) {
            throw new InvalidExcursionsQueryException("from");
        }
        if (end.isBefore(FridgeReadingsUseCase.EARLIEST) || end.isAfter(FridgeReadingsUseCase.LATEST)) {
            throw new InvalidExcursionsQueryException("to");
        }
        if (!start.isBefore(end)) {
            throw new InvalidExcursionsQueryException("from");
        }
        if (Duration.between(start, end).compareTo(MAX_HISTORY) > 0) {
            throw new InvalidExcursionsQueryException("to");
        }
        return new Period(start, end);
    }

    public DashboardSettings settings() {
        return settings;
    }

    private Freshness freshness() {
        return new Freshness(clock.instant(), settings.staleAfter());
    }
}
