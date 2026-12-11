package ec.yawar.coldchain.application;

import ec.yawar.coldchain.application.FridgeDashboard.Freshness;
import ec.yawar.coldchain.application.FridgeDashboard.FridgePage;
import ec.yawar.coldchain.application.FridgeDashboard.FridgeSummary;
import ec.yawar.coldchain.application.FridgeDashboard.Overview;
import ec.yawar.coldchain.application.FridgeErrors.FridgeNotFoundException;
import ec.yawar.coldchain.domain.FridgeStatus;
import java.time.Clock;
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

    private final FridgeDashboard dashboard;
    private final DashboardSettings settings;
    private final Clock clock;

    FridgeDashboardUseCase(FridgeDashboard dashboard, DashboardSettings settings, Clock clock) {
        this.dashboard = dashboard;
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

    public DashboardSettings settings() {
        return settings;
    }

    private Freshness freshness() {
        return new Freshness(clock.instant(), settings.staleAfter());
    }
}
