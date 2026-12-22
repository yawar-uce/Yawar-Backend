package ec.yawar.inventory.application;

import ec.yawar.inventory.application.UnitLifecycleService.UnitNotFoundException;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.InventoryQueries;
import ec.yawar.inventory.application.port.out.InventoryQueries.HistoryPage;
import ec.yawar.inventory.application.port.out.InventoryQueries.StockLine;
import ec.yawar.inventory.application.port.out.InventoryQueries.Summary;
import ec.yawar.inventory.application.port.out.InventoryQueries.UnitFilter;
import ec.yawar.inventory.application.port.out.InventoryQueries.UnitPage;
import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.StockThresholds;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The read use cases of the REST API. They add what a query needs from the application — the current instant and the
 * "about to expire" window — and leave the SQL to the port. Who may call which one is decided by the security
 * configuration; a hospital only ever reaches {@link #stock}.
 */
@Service
@Transactional(readOnly = true)
public class InventoryQueryService {

    public static final int MAX_PAGE_SIZE = 50;
    public static final int MAX_EXPIRING_DAYS = 365;

    /**
     * One line of the aggregated stock and whether it is below its minimum.
     *
     * @param critical {@code available} is below the minimum of the bank and blood type (RF-23): the same rule as the
     *                 stock alert, read at the moment of the query
     */
    public record StockLevel(StockLine line, boolean critical) {
    }

    private final InventoryQueries queries;
    private final BloodUnitRepository units;
    private final StockRepository thresholds;
    private final InventorySettings settings;
    private final Clock clock;

    public InventoryQueryService(InventoryQueries queries, BloodUnitRepository units, StockRepository thresholds,
            InventorySettings settings, Clock clock) {
        this.queries = queries;
        this.units = units;
        this.thresholds = thresholds;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * AVAILABLE, unexpired units by bank, blood type and component, sorted by them. Every filter is optional.
     *
     * <p>A stock that ran out has no row to count, so it is added here with 0 units when it is critical, that is,
     * while its minimum is above 0: otherwise the worst shortage would be the one a hospital cannot see. The stocks
     * looked at are the ones the stock monitor knows ({@link StockRepository#knownKeys()}); nothing is written.
     */
    public List<StockLevel> stock(UUID bankId, BloodType bloodType, Component component) {
        StockThresholds minimums = thresholds.loadThresholds();
        List<StockLine> lines = new ArrayList<>(queries.stock(bankId, bloodType, component, clock.instant()));
        Set<StockKey> counted = new HashSet<>();
        for (StockLine line : lines) {
            counted.add(new StockKey(line.bankId(), line.bloodType(), line.component()));
        }
        for (StockKey key : thresholds.knownKeys()) {
            boolean asked = (bankId == null || bankId.equals(key.bankId()))
                    && (bloodType == null || bloodType == key.bloodType())
                    && (component == null || component == key.component());
            if (asked && !counted.contains(key) && minimums.isCritical(key.bankId(), key.bloodType(), 0)) {
                lines.add(new StockLine(key.bankId(), key.bloodType(), key.component(), 0, null));
            }
        }
        lines.sort(STOCK_ORDER);
        return lines.stream()
                .map(line -> new StockLevel(line,
                        minimums.isCritical(line.bankId(), line.bloodType(), line.available())))
                .toList();
    }

    /** The order of the stock query (bank, blood type and component as text), kept for the lines added to it. */
    private static final Comparator<StockLine> STOCK_ORDER = Comparator
            .comparing((StockLine line) -> line.bankId().toString())
            .thenComparing(line -> line.bloodType().name())
            .thenComparing(line -> line.component().name());

    /** The dashboard summary; "about to expire" uses the configured window ({@code stock.expiring-days}). */
    public Summary summary(UUID bankId) {
        Instant now = clock.instant();
        return queries.summary(bankId, now, now.plus(settings.expiringWindow()));
    }

    /** @param expiringWithinDays null = no expiry filter; otherwise units that expire within that many days */
    public UnitPage units(BloodType bloodType, Component component, UnitStatus status, UUID bankId,
            Integer expiringWithinDays, int page, int size) {
        Instant before = expiringWithinDays == null ? null
                : clock.instant().plus(Duration.ofDays(expiringWithinDays));
        return queries.units(new UnitFilter(bloodType, component, status, bankId, before), page, size);
    }

    /** @throws UnitNotFoundException no such unit */
    public BloodUnit unit(UUID id) {
        return units.findById(id).orElseThrow(UnitNotFoundException::new);
    }

    /**
     * The changes of state of a unit, oldest first.
     *
     * @throws UnitNotFoundException no such unit
     */
    public HistoryPage unitHistory(UUID unitId, int page, int size) {
        if (units.findById(unitId).isEmpty()) {
            throw new UnitNotFoundException();
        }
        return queries.unitHistory(unitId, page, size);
    }

    public int expiringDays() {
        return Math.toIntExact(settings.expiringWindow().toDays());
    }

    public Instant now() {
        return clock.instant();
    }
}
