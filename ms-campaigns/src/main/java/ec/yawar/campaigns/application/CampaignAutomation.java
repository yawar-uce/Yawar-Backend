package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * What happens to the campaigns without a person asking: drafts born from alerts, and the number that arrives. Each
 * method is one transaction (the one of the consumer that calls it): the campaign and its messages, or nothing.
 */
@Service
public class CampaignAutomation {

    /** What an alert did. */
    public enum Draft {
        /** A draft was born and its number was asked for. */
        CREATED,
        /** A campaign for that blood type and point is DRAFT, READY or ACTIVE: one is enough. */
        ALREADY_OPEN,
        /** The last campaign for that blood type and point ended too recently. */
        WAITING
    }

    private final CampaignStore store;
    private final Outbox outbox;
    private final UnitOfWork work;
    private final CampaignSettings settings;
    private final Clock clock;

    CampaignAutomation(CampaignStore store, Outbox outbox, UnitOfWork work, CampaignSettings settings, Clock clock) {
        this.store = store;
        this.outbox = outbox;
        this.work = work;
        this.settings = settings;
        this.clock = clock;
    }

    /** The stock of a blood type fell below its minimum in a bank: a draft for the donors of that point. */
    public Draft stockCritical(BloodType bloodType, UUID bankId, boolean demo) {
        return draft(CampaignOrigin.STOCK_ALERT, bloodType, bankId, null, demo);
    }

    /** More demand than stock is expected in the week that starts on {@code week}: a draft for every point. */
    public Draft shortagePredicted(BloodType bloodType, LocalDate week, boolean demo) {
        return draft(CampaignOrigin.SHORTAGE_FORECAST, bloodType, null, week, demo);
    }

    /**
     * The read of the open campaign only saves work: two alerts at the same time both pass it, and the unique index
     * refuses the second insert (its transaction fails and its message is delivered again, to find the first).
     */
    private Draft draft(CampaignOrigin origin, BloodType bloodType, UUID pointId, LocalDate week, boolean demo) {
        return work.run(() -> {
            if (store.findOpen(bloodType, pointId).isPresent()) {
                return Draft.ALREADY_OPEN;
            }
            Instant now = now();
            Optional<Instant> lastEnd = store.lastEndedAt(bloodType, pointId);
            if (lastEnd.isPresent() && now.isBefore(lastEnd.get().plus(settings.autoDraftWait()))) {
                return Draft.WAITING;
            }
            CampaignTemplate template = CampaignTemplates.find(CampaignTemplates.DEFAULT_ID).orElseThrow();
            Campaign campaign = Campaign.draft(UUID.randomUUID(), origin, demo,
                    new Definition(bloodType, pointId, template, Campaign.DEFAULT_DURATION_DAYS), week,
                    UUID.randomUUID(), now);
            store.insert(campaign);
            outbox.append(CampaignMessages.count(campaign));
            return Draft.CREATED;
        });
    }

    /**
     * The number of donors arrived: the campaign that waits for that question becomes READY. An answer nobody waits
     * for (an older question, a repeat, a cancelled campaign) changes nothing.
     */
    public void counted(UUID audienceId, int total) {
        work.run(() -> {
            Optional<Campaign> waiting = store.findByAudienceRequest(audienceId);
            if (waiting.isEmpty()) {
                return null;
            }
            Instant now = now();
            Campaign ready = waiting.get().counted(audienceId, total, now);
            if (ready == waiting.get()) {
                return null;
            }
            store.update(ready);
            if (launchesAlone(ready, total)) {
                CampaignLaunch.start(ready, now, store, outbox);
            }
            return null;
        });
    }

    /**
     * Only when it is turned on, and then only a campaign born from an alert, with somebody to invite and no more
     * than the limit. A campaign born from fictitious data is never launched alone, and one made by hand is launched
     * by hand.
     */
    private boolean launchesAlone(Campaign ready, int total) {
        return settings.autoLaunch() && !ready.demo() && ready.origin() != CampaignOrigin.MANUAL
                && total > 0 && total <= settings.autoLaunchMax();
    }

    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
