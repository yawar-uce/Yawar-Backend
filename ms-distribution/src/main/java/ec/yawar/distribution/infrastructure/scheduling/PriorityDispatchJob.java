package ec.yawar.distribution.infrastructure.scheduling;

import ec.yawar.distribution.application.PriorityDispatcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Runs {@link PriorityDispatcher} every {@code yawar.distribution.dispatcher.interval} until there is no place or nobody
 * waiting. One replica at a time ({@link AdvisoryLock}), so the limit of reservations in flight holds for all of them;
 * the rows are locked with {@code FOR UPDATE SKIP LOCKED} as well, so no reservation is sent twice even without it.
 */
@Component
public class PriorityDispatchJob {

    /** Name hashed into the advisory lock key. */
    public static final String LOCK_NAME = "distribution-priority-dispatch";

    private static final Logger log = LoggerFactory.getLogger(PriorityDispatchJob.class);

    /** Outcome of a run; {@code skipped} means another instance holds the lock. */
    public record Result(int sent, boolean skipped) {
        static final Result SKIPPED_RUN = new Result(0, true);
    }

    private final AdvisoryLock lock;
    private final PriorityDispatcher dispatcher;
    private final boolean enabled;

    PriorityDispatchJob(AdvisoryLock lock, PriorityDispatcher dispatcher,
            @Value("${yawar.distribution.dispatcher.enabled:true}") boolean enabled) {
        this.lock = lock;
        this.dispatcher = dispatcher;
        this.enabled = enabled;
    }

    @Scheduled(fixedDelayString = "${yawar.distribution.dispatcher.interval:500ms}")
    void scheduled() {
        if (!enabled) {
            return;
        }
        try {
            Result result = run();
            if (result.sent() > 0) {
                log.info("Priority dispatcher asked for the units of {} request(s)", result.sent());
            }
        } catch (RuntimeException e) {
            log.error("Priority dispatcher failed; it will run again on the next tick", e);
        }
    }

    public Result run() {
        return lock.runExclusively(LOCK_NAME, () -> {
            int sent = 0;
            while (dispatcher.dispatchNext()) {
                sent++;
            }
            return new Result(sent, false);
        }).orElse(Result.SKIPPED_RUN);
    }
}
