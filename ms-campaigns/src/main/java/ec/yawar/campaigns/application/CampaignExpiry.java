package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Closes the ACTIVE campaigns whose last day has passed, with {@code closeReason} EXPIRED. Each campaign is one
 * transaction: its new state and its event, or nothing. Several instances may run at once: the write is conditional
 * on the version, so one of them closes a campaign and the others skip it.
 */
@Service
public class CampaignExpiry {

    /** The most campaigns one run closes; what is left waits for the next run. */
    static final int BATCH = 100;

    private final CampaignStore store;
    private final Outbox outbox;
    private final UnitOfWork work;
    private final CampaignResults results;
    private final Clock clock;

    CampaignExpiry(CampaignStore store, Outbox outbox, UnitOfWork work, CampaignResults results, Clock clock) {
        this.store = store;
        this.outbox = outbox;
        this.work = work;
        this.results = results;
        this.clock = clock;
    }

    /** @return campaigns closed by this call */
    public int closeExpired() {
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        int closed = 0;
        for (Campaign candidate : store.expired(now, BATCH)) {
            try {
                if (work.run(() -> close(candidate.id(), now))) {
                    closed++;
                }
            } catch (StaleCampaignException | ConcurrentChangeException takenByAnother) {
                // Another instance, or a person, changed it first: the next run looks again.
            }
        }
        return closed;
    }

    /** Reads it again inside the transaction: since the list it may have been closed or cancelled. */
    private boolean close(UUID id, Instant now) {
        Optional<Campaign> current = store.find(id);
        if (current.isEmpty() || !current.get().expired(now)) {
            return false;
        }
        Campaign closed = current.get().close(CloseReason.EXPIRED, now);
        store.update(closed);
        outbox.append(CampaignMessages.closed(closed, results.totals(closed.id())));
        return true;
    }
}
