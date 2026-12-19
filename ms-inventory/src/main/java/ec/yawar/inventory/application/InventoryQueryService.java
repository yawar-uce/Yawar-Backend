package ec.yawar.inventory.application;

import ec.yawar.inventory.application.UnitLifecycleService.UnitNotFoundException;
import ec.yawar.inventory.application.port.out.BloodUnitRepository;
import ec.yawar.inventory.application.port.out.InventoryQueries;
import ec.yawar.inventory.application.port.out.InventoryQueries.StockLine;
import ec.yawar.inventory.application.port.out.InventoryQueries.Summary;
import ec.yawar.inventory.application.port.out.InventoryQueries.UnitFilter;
import ec.yawar.inventory.application.port.out.InventoryQueries.UnitPage;
import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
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

    private final InventoryQueries queries;
    private final BloodUnitRepository units;
    private final InventorySettings settings;
    private final Clock clock;

    public InventoryQueryService(InventoryQueries queries, BloodUnitRepository units, InventorySettings settings,
            Clock clock) {
        this.queries = queries;
        this.units = units;
        this.settings = settings;
        this.clock = clock;
    }

    /** AVAILABLE, unexpired units by bank, blood type and component. Every filter is optional. */
    public List<StockLine> stock(UUID bankId, BloodType bloodType, Component component) {
        return queries.stock(bankId, bloodType, component, clock.instant());
    }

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

    public int expiringDays() {
        return Math.toIntExact(settings.expiringWindow().toDays());
    }

    public Instant now() {
        return clock.instant();
    }
}
