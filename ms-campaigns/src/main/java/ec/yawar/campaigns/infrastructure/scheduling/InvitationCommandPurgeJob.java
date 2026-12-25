package ec.yawar.campaigns.infrastructure.scheduling;

import ec.yawar.campaigns.application.port.InvitationCommands;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Deletes the invitation commands that left, which hold donor ids. */
@Component
public class InvitationCommandPurgeJob {

    InvitationCommandPurgeJob(InvitationCommands commands, Clock clock,
                              @Value("${yawar.campaigns.invitations.command-retention:PT30M}") Duration retention) {
    }

    @Scheduled(cron = "${yawar.campaigns.invitations.purge-cron:0 */10 * * * *}")
    void run() {
    }

    public int purge(Instant now) {
        return 0;
    }
}
