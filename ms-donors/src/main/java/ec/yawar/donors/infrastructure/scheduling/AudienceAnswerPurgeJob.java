package ec.yawar.donors.infrastructure.scheduling;

import ec.yawar.donors.application.ResolveAudienceUseCase;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes the published answers to {@code donors.resolve-audience} from the outbox (YAW-407). They are the only
 * messages of this service that hold donor ids in bulk, and the platform keeps a published row for 7 days: these go
 * {@code answer-retention} after their publication (30 minutes; ms-campaigns has them by then, and the broker
 * redelivers what it did not acknowledge). The job runs every 10 minutes, so no id outlives the hour; a retention
 * over {@link #LONGEST_RETENTION} would allow it and stops the service at startup.
 *
 * <p>A row that was never published stays: it is still owed to ms-campaigns. Several replicas may run at once: the
 * statement is one DELETE and deleting twice is harmless.
 */
@Component
public class AudienceAnswerPurgeJob {

    static final Duration LONGEST_RETENTION = Duration.ofMinutes(50);

    private static final Logger log = LoggerFactory.getLogger(AudienceAnswerPurgeJob.class);

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration retention;

    AudienceAnswerPurgeJob(JdbcClient jdbc, Clock clock,
                           @Value("${yawar.donors.audience.answer-retention:PT30M}") Duration retention) {
        if (retention.isNegative() || retention.compareTo(LONGEST_RETENTION) > 0) {
            throw new IllegalStateException("yawar.donors.audience.answer-retention must be between PT0S and "
                    + LONGEST_RETENTION + ": the answers hold donor ids and may not outlive one hour");
        }
        this.jdbc = jdbc;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(cron = "${yawar.donors.audience.purge-cron:0 */10 * * * *}")
    void scheduled() {
        try {
            int deleted = purge(clock.instant());
            if (deleted > 0) {
                log.info("Deleted {} published audience answer(s) from the outbox", deleted);
            }
        } catch (RuntimeException e) {
            // The type is enough, and the next tick tries again.
            log.error("The purge of the audience answers failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }

    /**
     * @param now the instant the retention is counted back from
     * @return rows deleted
     */
    public int purge(Instant now) {
        return jdbc.sql("DELETE FROM outbox WHERE event_type = ? AND published_at IS NOT NULL AND published_at <= ?")
                .params(ResolveAudienceUseCase.ANSWER, Timestamp.from(now.minus(retention)))
                .update();
    }
}
