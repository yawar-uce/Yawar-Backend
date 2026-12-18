package ec.yawar.inventory.infrastructure.scheduling;

import ec.yawar.inventory.application.InventorySettings;
import ec.yawar.inventory.application.ReservationService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Releases the confirmed reservations that were not dispatched within their time to live (30 min, YAW-DOC-07 §7.3.3):
 * their units go back to AVAILABLE and {@code inventory.reservation.released} is published with reason EXPIRED, so a
 * saga that died does not hold blood for ever. One replica at a time ({@link AdvisoryLock}), batches with
 * {@code FOR UPDATE SKIP LOCKED}, idempotent.
 */
@Component
public class ReservationTtlJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "inventory-reservation-ttl";

    private static final Logger log = LoggerFactory.getLogger(ReservationTtlJob.class);

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int released, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, true);
    }

    private final AdvisoryLock lock;
    private final ReservationService reservations;
    private final InventorySettings settings;

    ReservationTtlJob(AdvisoryLock lock, ReservationService reservations, InventorySettings settings) {
        this.lock = lock;
        this.reservations = reservations;
        this.settings = settings;
    }

    // "-" disables the trigger (tests call run() themselves).
    @Scheduled(cron = "${yawar.inventory.reservation.sweep-cron:0 * * * * *}")
    void scheduled() {
        try {
            Result result = run();
            if (!result.skipped() && result.released() > 0) {
                log.info("Reservation sweep released {} expired reservation(s)", result.released());
            }
        } catch (RuntimeException e) {
            log.error("Reservation sweep failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        return lock.runExclusively(LOCK_NAME, () -> {
            int total = 0;
            int batch;
            do {
                batch = reservations.releaseExpired();
                total += batch;
            } while (batch == settings.batchSize());
            return new Result(total, false);
        }).orElse(Result.SKIPPED_RUN);
    }
}
