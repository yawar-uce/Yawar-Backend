package ec.yawar.inventory.application.port.out;

import ec.yawar.inventory.application.StockKey;
import ec.yawar.inventory.domain.StockThresholds;
import java.time.Instant;
import java.util.OptionalLong;
import java.util.Set;

/** Stock counts of the write model, the thresholds and the memory of which stocks are critical right now. */
public interface StockRepository {

    /** AVAILABLE units of the key that have not expired at {@code now}. */
    long countAvailable(StockKey key, Instant now);

    /** Every (bank, blood type, component) that has a typed unit or an alert: what a full evaluation looks at. */
    Set<StockKey> knownKeys();

    /**
     * Remembers that the stock of the key is critical. One atomic statement: of several transactions that notice it
     * at once, exactly one gets a value back.
     *
     * @return the new version of the alert when this call raised it; empty when it was already raised
     */
    OptionalLong raiseAlert(StockKey key);

    /** The stock recovered: the next shortage raises the alert again. */
    void clearAlert(StockKey key);

    StockThresholds loadThresholds();

    /**
     * Replaces the whole threshold configuration and returns it with its new version.
     *
     * @throws StaleThresholdsVersionException the stored version is not {@code expectedVersion}
     */
    StockThresholds replaceThresholds(StockThresholds thresholds, long expectedVersion);

    class StaleThresholdsVersionException extends RuntimeException {

        public static final String ERROR_CODE = "stale-thresholds";

        public StaleThresholdsVersionException() {
            super(ERROR_CODE);
        }
    }
}
