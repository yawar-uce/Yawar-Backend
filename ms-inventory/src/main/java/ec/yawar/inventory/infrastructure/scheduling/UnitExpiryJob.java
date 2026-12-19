package ec.yawar.inventory.infrastructure.scheduling;

import ec.yawar.inventory.application.InventorySettings;
import ec.yawar.inventory.application.StockMonitor;
import ec.yawar.inventory.application.UnitLifecycleService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Discards the units that reached their expiry (RF-21): QUARANTINE and AVAILABLE units with
 * {@code expires_at <= now} become DISCARDED with reason EXPIRED and {@code inventory.unit.expired} is published for
 * each. Then every stock is compared with its minimum once more, which also catches a shortage that two concurrent
 * transactions could not see of each other.
 *
 * <p>One replica at a time ({@link AdvisoryLock}); batches in their own short transactions, rows picked with
 * {@code FOR UPDATE SKIP LOCKED}; idempotent: a second run finds nothing left. Reservations never pick an expired
 * unit even between runs: the FEFO query itself filters {@code expires_at > now} (RN-06).
 */
@Component
public class UnitExpiryJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "inventory-unit-expiry";

    private static final Logger log = LoggerFactory.getLogger(UnitExpiryJob.class);

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int expired, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, true);
    }

    private final AdvisoryLock lock;
    private final UnitLifecycleService units;
    private final StockMonitor stock;
    private final InventorySettings settings;

    UnitExpiryJob(AdvisoryLock lock, UnitLifecycleService units, StockMonitor stock, InventorySettings settings) {
        this.lock = lock;
        this.units = units;
        this.stock = stock;
        this.settings = settings;
    }

    // "-" disables the trigger (tests call run() themselves).
    @Scheduled(cron = "${yawar.inventory.expiry.cron:0 */15 * * * *}")
    void scheduled() {
        try {
            Result result = run();
            if (result.skipped()) {
                log.info("Unit expiry skipped: another instance holds the lock");
            } else {
                log.info("Unit expiry discarded {} unit(s)", result.expired());
            }
        } catch (RuntimeException e) {
            log.error("Unit expiry failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        return lock.runExclusively(LOCK_NAME, () -> {
            int total = 0;
            int batch;
            do {
                batch = units.expireBatch();
                total += batch;
            } while (batch == settings.batchSize());
            stock.evaluateAll();
            return new Result(total, false);
        }).orElse(Result.SKIPPED_RUN);
    }
}
