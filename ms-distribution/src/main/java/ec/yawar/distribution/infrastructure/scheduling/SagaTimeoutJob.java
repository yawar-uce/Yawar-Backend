package ec.yawar.distribution.infrastructure.scheduling;

import ec.yawar.distribution.application.DistributionSettings;
import ec.yawar.distribution.application.SagaTimeouts;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Looks for steps of the saga without answer ({@link SagaTimeouts}). One replica at a time ({@link AdvisoryLock}),
 * batches with {@code FOR UPDATE SKIP LOCKED}, idempotent.
 */
@Component
public class SagaTimeoutJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "distribution-saga-timeout";

    private static final Logger log = LoggerFactory.getLogger(SagaTimeoutJob.class);

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int timedOut, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, true);
    }

    private final AdvisoryLock lock;
    private final SagaTimeouts timeouts;
    private final DistributionSettings settings;

    SagaTimeoutJob(AdvisoryLock lock, SagaTimeouts timeouts, DistributionSettings settings) {
        this.lock = lock;
        this.timeouts = timeouts;
        this.settings = settings;
    }

    // "-" disables the trigger (tests call run() themselves).
    @Scheduled(cron = "${yawar.distribution.saga.sweep-cron:*/30 * * * * *}")
    void scheduled() {
        try {
            Result result = run();
            if (result.timedOut() > 0) {
                log.info("Saga sweep gave up {} step(s) without answer", result.timedOut());
            }
        } catch (RuntimeException e) {
            log.error("Saga sweep failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        return lock.runExclusively(LOCK_NAME, () -> {
            int total = 0;
            int batch;
            do {
                batch = timeouts.giveUpOverdue();
                total += batch;
            } while (batch == settings.batchSize());
            return new Result(total, false);
        }).orElse(Result.SKIPPED_RUN);
    }
}
