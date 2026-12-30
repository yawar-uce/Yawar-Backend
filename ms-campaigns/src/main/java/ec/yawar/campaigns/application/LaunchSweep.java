package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.InvitationCommands;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.application.port.Invitations.Progress;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Finishes what a launch or a cancellation left half done. Two things can stay behind, and both are safe to repeat,
 * also by several instances at once:
 *
 * <ul>
 *   <li>An ACTIVE campaign whose pages all arrived and left nobody to invite. The page that completes a launch closes
 *       it, but two pages handled at the same moment do not see each other, and neither does.</li>
 *   <li>A cancelled campaign with invitations that still wait: the service stopped between storing the cancellation
 *       and taking them back, the relay held some of them, or a page was being stored while the campaign was
 *       cancelled. Only the campaigns cancelled in the last day are looked at; nothing waits in the outbox that
 *       long.</li>
 * </ul>
 */
@Service
public class LaunchSweep {

    /** The most campaigns of each kind one run looks at; what is left waits for the next run. */
    static final int BATCH = 100;
    static final Duration CANCELLED_NOT_LONG_AGO = Duration.ofDays(1);

    /**
     * @param closed  campaigns closed because nobody was left to invite
     * @param stopped invitations of cancelled campaigns stopped before they left
     */
    public record Result(int closed, int stopped) {
    }

    private final CampaignStore store;
    private final Invitations invitations;
    private final InvitationCommands commands;
    private final Outbox outbox;
    private final UnitOfWork work;
    private final CampaignResults results;
    private final Clock clock;

    LaunchSweep(CampaignStore store, Invitations invitations, InvitationCommands commands, Outbox outbox,
                UnitOfWork work, CampaignResults results, Clock clock) {
        this.store = store;
        this.invitations = invitations;
        this.commands = commands;
        this.outbox = outbox;
        this.work = work;
        this.results = results;
        this.clock = clock;
    }

    public Result sweep() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        int closed = 0;
        CampaignStore.Filter active = new CampaignStore.Filter(CampaignStatus.ACTIVE, null, null);
        for (Campaign candidate : store.search(active, 0, BATCH).items()) {
            if (!nobodyWasLeft(candidate)) {
                continue;
            }
            try {
                if (work.run(() -> close(candidate.id(), now))) {
                    closed++;
                }
            } catch (StaleCampaignException | ConcurrentChangeException takenByAnother) {
                // Another instance, or a person, changed it first: the next run looks again.
            }
        }
        int stopped = 0;
        for (Campaign cancelled : store.cancelledAfterLaunch(now.minus(CANCELLED_NOT_LONG_AGO), BATCH)) {
            stopped += commands.withdraw(cancelled.id(), cancelled.audience().requestId(), now);
        }
        return new Result(closed, stopped);
    }

    private boolean nobodyWasLeft(Campaign campaign) {
        Progress progress = invitations.progress(campaign.audience().requestId());
        return progress.complete() && progress.recipients() == 0;
    }

    /** Reads it again inside the transaction: since the list it may have been closed or cancelled. */
    private boolean close(UUID id, Instant now) {
        Optional<Campaign> current = store.find(id);
        if (current.isEmpty() || current.get().status() != CampaignStatus.ACTIVE || !nobodyWasLeft(current.get())) {
            return false;
        }
        Campaign closed = current.get().close(CloseReason.NO_RECIPIENTS, now);
        store.update(closed);
        outbox.append(CampaignMessages.closed(closed, results.totals(closed.id())));
        return true;
    }
}
