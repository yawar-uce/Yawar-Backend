package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.port.InvitationCommands;
import ec.yawar.campaigns.application.port.Invitations;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Deletes the published commands {@code notifications.send-invitation} from the outbox (YAW-409). They are the only
 * documents of this service that hold donor ids, and the platform keeps a published message for 7 days: these go
 * {@code command-retention} after their publication (30 minutes; ms-notifications has them by then, and the broker
 * redelivers what it did not acknowledge). The job runs every 10 minutes, so no id outlives the hour; a retention over
 * {@link #LONGEST_RETENTION} would allow it and stops the service at startup.
 *
 * <p>The same run forgets the id an invitation travels with ({@code publicId}) once the invitation is
 * {@code id-retention} old (24 hours, the most allowed) and its outcome has not taken the id away yet (YAW-430):
 * ms-notifications keeps that id next to the donor. The invitation stays as it was; an outcome that arrives later
 * finds nothing.
 *
 * <p>A command that was never published stays: it is still owed to ms-notifications. Several replicas may run at
 * once: deleting twice is harmless.
 */
@Component
public class InvitationCommandPurgeJob {

    static final Duration LONGEST_RETENTION = Duration.ofMinutes(50);
    static final Duration LONGEST_ID_RETENTION = Duration.ofHours(24);

    private static final Logger log = LoggerFactory.getLogger(InvitationCommandPurgeJob.class);

    private final InvitationCommands commands;
    private final Invitations invitations;
    private final Clock clock;
    private final Duration retention;
    private final Duration idRetention;

    InvitationCommandPurgeJob(InvitationCommands commands, Invitations invitations, Clock clock,
                              @Value("${yawar.campaigns.invitations.command-retention:PT30M}") Duration retention,
                              @Value("${yawar.campaigns.invitations.id-retention:PT24H}") Duration idRetention) {
        if (retention.isNegative() || retention.compareTo(LONGEST_RETENTION) > 0) {
            throw new IllegalStateException("yawar.campaigns.invitations.command-retention must be between PT0S and "
                    + LONGEST_RETENTION + ": the commands hold donor ids and may not outlive one hour");
        }
        if (idRetention.isNegative() || idRetention.compareTo(LONGEST_ID_RETENTION) > 0) {
            throw new IllegalStateException("yawar.campaigns.invitations.id-retention must be between PT0S and "
                    + LONGEST_ID_RETENTION + ": ms-notifications keeps the id of an invitation next to the donor");
        }
        this.commands = commands;
        this.invitations = invitations;
        this.clock = clock;
        this.retention = retention;
        this.idRetention = idRetention;
    }

    @Scheduled(cron = "${yawar.campaigns.invitations.purge-cron:0 */10 * * * *}")
    void run() {
        try {
            int deleted = purge(clock.instant());
            if (deleted > 0) {
                log.info("Deleted {} published invitation command(s) from the outbox", deleted);
            }
        } catch (RuntimeException e) {
            // The type is enough, and the next tick tries again.
            log.error("The purge of the invitation commands failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
        try {
            int forgotten = forgetIds(clock.instant());
            if (forgotten > 0) {
                // How many only: an invitation is never written to a log.
                log.info("Forgot the id of {} invitation(s) whose outcome did not arrive in time", forgotten);
            }
        } catch (RuntimeException e) {
            log.error("Forgetting the ids of the old invitations failed ({}); it will run again on the next tick",
                    e.getClass().getSimpleName());
        }
    }

    /**
     * @param now the instant the retention is counted back from
     * @return commands deleted
     */
    public int purge(Instant now) {
        return commands.purgePublished(now.minus(retention));
    }

    /**
     * @param now the instant the retention of the ids is counted back from
     * @return invitations whose id was forgotten
     */
    public int forgetIds(Instant now) {
        return invitations.forgetIds(now.minus(idRetention));
    }
}
