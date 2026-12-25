package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.Contacts;
import ec.yawar.campaigns.application.port.DonorKeys;
import ec.yawar.campaigns.application.port.Invitations;
import ec.yawar.campaigns.application.port.Invitations.Invitation;
import ec.yawar.campaigns.application.port.Invitations.Page;
import ec.yawar.campaigns.application.port.Invitations.Progress;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * The pages with the donors a launched campaign may invite, as ms-donors answers them: at least once and in any
 * order. A donor id lives here only while its page is handled: what is kept is its key, and the id leaves in the
 * command to ms-notifications.
 */
@Service
public class LaunchPages {

    /** What a page did. */
    public enum Outcome {
        /** Its donors were invited (maybe none of them could be). */
        INVITED,
        /** The page had been handled already. */
        REPEATED,
        /** No ACTIVE campaign waits for it: an unknown question, or a campaign cancelled or closed meanwhile. */
        IGNORED
    }

    /** @param invitations how many invitations the page created */
    public record Result(Outcome outcome, int invitations) {
    }

    private final CampaignStore store;
    private final Invitations invitations;
    private final Contacts contacts;
    private final DonorKeys keys;
    private final Outbox outbox;
    private final CampaignResults results;
    private final InvitationSettings settings;
    private final Clock clock;

    LaunchPages(CampaignStore store, Invitations invitations, Contacts contacts, DonorKeys keys, Outbox outbox,
                CampaignResults results, InvitationSettings settings, Clock clock) {
        this.store = store;
        this.invitations = invitations;
        this.contacts = contacts;
        this.keys = keys;
        this.outbox = outbox;
        this.results = results;
        this.settings = settings;
        this.clock = clock;
    }

    /**
     * Runs inside the transaction of the consumer: the invitations of the page, their commands and the mark of the
     * page, or nothing. The reservations of the donors are the exception (see {@link Contacts#reserve}): they are
     * kept, and the page that comes back after a failure finds them as its own.
     */
    public Result page(UUID launchId, int page, int pages, List<UUID> donorIds) {
        Optional<Campaign> waiting = store.findByAudienceRequest(launchId);
        if (waiting.isEmpty() || waiting.get().status() != CampaignStatus.ACTIVE) {
            return new Result(Outcome.IGNORED, 0);
        }
        if (invitations.seen(launchId, page)) {
            return new Result(Outcome.REPEATED, 0);
        }
        Campaign campaign = waiting.get();
        Instant now = clock.instant().truncatedTo(ChronoUnit.MILLIS);
        Map<String, UUID> donors = new LinkedHashMap<>();
        donorIds.forEach(id -> donors.putIfAbsent(keys.of(id), id));
        Set<String> free = contacts.reserve(donors.keySet(), launchId, now, now.plus(settings.interval()));

        List<Invitation> born = new ArrayList<>();
        for (String key : free) {
            born.add(new Invitation(UUID.randomUUID(), campaign.id(), key, now));
        }
        invitations.add(new Page(launchId, campaign.id(), page, pages), born);
        CampaignTemplate template = CampaignTemplates.find(campaign.templateId())
                .orElseThrow(UnknownTemplateException::new);
        for (Invitation invitation : born) {
            UUID donorId = donors.get(invitation.donorKey());
            Conversations.ofItsOwn(() -> outbox.append(CampaignMessages.invitation(invitation.id(), donorId, template)));
        }
        closeIfNobodyWasLeft(campaign, launchId, now);
        return new Result(Outcome.INVITED, born.size());
    }

    /** Every page arrived and none left a donor to invite: the campaign never stays active and empty. */
    private void closeIfNobodyWasLeft(Campaign campaign, UUID launchId, Instant now) {
        Progress progress = invitations.progress(launchId);
        if (progress.complete() && progress.recipients() == 0) {
            Campaign closed = campaign.close(CloseReason.NO_RECIPIENTS, now);
            store.update(closed);
            // The page named donors: the event of the campaign shares no conversation with it.
            Conversations.ofItsOwn(
                    () -> outbox.append(CampaignMessages.closed(closed, results.totals(closed.id()))));
        }
    }
}
