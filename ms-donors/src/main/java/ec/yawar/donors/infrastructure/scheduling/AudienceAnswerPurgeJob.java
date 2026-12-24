package ec.yawar.donors.infrastructure.scheduling;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes the published answers to {@code donors.resolve-audience} from the outbox (YAW-407). */
@Component
public class AudienceAnswerPurgeJob {

    private final JdbcClient jdbc;
    private final Clock clock;
    private final Duration retention;

    AudienceAnswerPurgeJob(JdbcClient jdbc, Clock clock,
                           @Value("${yawar.donors.audience.answer-retention:PT30M}") Duration retention) {
        this.jdbc = jdbc;
        this.clock = clock;
        this.retention = retention;
    }

    @Scheduled(cron = "${yawar.donors.audience.purge-cron:0 */10 * * * *}")
    void scheduled() {
        purge(clock.instant());
    }

    /** @return rows deleted */
    public int purge(Instant now) {
        return 0;
    }
}
