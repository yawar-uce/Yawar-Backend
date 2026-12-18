package ec.yawar.inventory.application;

import ec.yawar.inventory.application.port.out.InventoryEvents;
import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.domain.StockThresholds;
import java.time.Clock;
import java.time.Instant;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.OptionalLong;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Compares the stock with its minimum (RF-23, HU-22) and publishes {@code inventory.stock.critical} when a stock falls
 * below it. Called by every use case that changes how many units are AVAILABLE, in the same transaction, for the keys
 * it touched; the expiry job also evaluates every known key, which catches what two transactions that ran at the same
 * time could not see of each other (READ COMMITTED).
 *
 * <p>One event per shortage: the alert row is raised by a single conditional statement, so of several transactions
 * that notice the same shortage only one publishes, and it is cleared when the stock is back at its minimum.
 */
@Service
public class StockMonitor {

    private final StockRepository stock;
    private final InventoryEvents events;
    private final Clock clock;

    public StockMonitor(StockRepository stock, InventoryEvents events, Clock clock) {
        this.stock = stock;
        this.events = events;
        this.clock = clock;
    }

    /** Evaluates the given keys inside the caller's transaction (or its own when there is none). */
    @Transactional
    public void evaluate(Collection<StockKey> keys) {
        Set<StockKey> distinct = new LinkedHashSet<>(keys);
        if (distinct.isEmpty()) {
            return;
        }
        StockThresholds thresholds = stock.loadThresholds();
        Instant now = clock.instant();
        for (StockKey key : distinct) {
            long available = stock.countAvailable(key, now);
            int minimum = thresholds.minimumFor(key.bankId(), key.bloodType());
            if (available < minimum) {
                OptionalLong raised = stock.raiseAlert(key);
                if (raised.isPresent()) {
                    events.stockCritical(key, available, minimum, raised.getAsLong());
                }
            } else {
                stock.clearAlert(key);
            }
        }
    }

    /** Evaluates every stock that has units or an alert; returns how many keys it looked at. */
    @Transactional
    public int evaluateAll() {
        Set<StockKey> keys = stock.knownKeys();
        evaluate(keys);
        return keys.size();
    }
}
