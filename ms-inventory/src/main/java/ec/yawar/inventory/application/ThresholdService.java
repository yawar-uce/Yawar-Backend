package ec.yawar.inventory.application;

import ec.yawar.inventory.application.port.out.StockRepository;
import ec.yawar.inventory.application.port.out.StockRepository.StaleThresholdsVersionException;
import ec.yawar.inventory.domain.StockThresholds;
import java.util.List;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The minimum stock by blood type and site (RF-23, HU-22), read by staff and replaced as a whole by an administrator.
 * After a replacement every stock is evaluated against the new minimums in the same transaction, so a threshold that
 * is raised above the current stock publishes {@code inventory.stock.critical} at once.
 */
@Service
public class ThresholdService {

    private final StockRepository stock;
    private final StockMonitor monitor;

    public ThresholdService(StockRepository stock, StockMonitor monitor) {
        this.stock = stock;
        this.monitor = monitor;
    }

    @Transactional(readOnly = true)
    public StockThresholds get() {
        return stock.loadThresholds();
    }

    /**
     * @param expectedVersion the version the administrator read (If-Match)
     * @throws StaleThresholdsVersionException somebody else changed the thresholds since
     * @throws StockThresholds.InvalidThresholdsException a minimum out of range or two rules for one bank and type
     */
    @Transactional
    public StockThresholds replace(long expectedVersion, int defaultMinimum, List<StockThresholds.Rule> rules) {
        StockThresholds stored = stock.replaceThresholds(new StockThresholds(defaultMinimum, rules, expectedVersion),
                expectedVersion);
        monitor.evaluateAll();
        return stored;
    }
}
