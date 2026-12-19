package ec.yawar.inventory.application.port.out;

import ec.yawar.inventory.domain.BloodType;
import ec.yawar.inventory.domain.BloodUnit;
import ec.yawar.inventory.domain.Component;
import ec.yawar.inventory.domain.UnitStatus;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * Read side of the inventory for the REST API: aggregated stock, the summary of the dashboard and the list of units.
 * Reads only, straight from the write tables with their indexes (the documented {@code availability_by_type} read
 * model is not needed at this volume; README, "Design principles").
 */
public interface InventoryQueries {

    /** @param earliestExpiry expiry of the available unit that expires first */
    record StockLine(UUID bankId, BloodType bloodType, Component component, long available, Instant earliestExpiry) {
    }

    record TypeTotal(BloodType bloodType, long available) {
    }

    record CriticalStock(UUID bankId, BloodType bloodType, Component component) {
    }

    /**
     * @param byBloodType  AVAILABLE, unexpired units per blood type (all eight types, zero included)
     * @param expiringSoon AVAILABLE units that expire before the horizon
     * @param critical     stocks below their minimum right now
     */
    record Summary(List<TypeTotal> byBloodType, long available, long quarantined, long reserved, long inTransit,
            long expiringSoon, Instant expiringBefore, List<CriticalStock> critical) {
    }

    /** Every member is optional (null = no filter). {@code expiringBefore} only matches units not in a final state. */
    record UnitFilter(BloodType bloodType, Component component, UnitStatus status, UUID bankId,
            Instant expiringBefore) {
    }

    record UnitPage(List<BloodUnit> items, int page, int size, long total) {
    }

    /** AVAILABLE, unexpired stock grouped by bank, blood type and component; every filter is optional. */
    List<StockLine> stock(UUID bankId, BloodType bloodType, Component component, Instant now);

    Summary summary(UUID bankId, Instant now, Instant expiringBefore);

    /** One page of units, the one that expires first first (then id). */
    UnitPage units(UnitFilter filter, int page, int size);
}
