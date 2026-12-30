package ec.yawar.campaigns.application;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.application.port.IdempotencyKeys;
import ec.yawar.campaigns.application.port.UnitOfWork;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** What staff does with the campaigns. Every change and its messages are stored in one transaction. */
@Service
public class CampaignService {

    private final CampaignStore store;
    private final IdempotencyKeys keys;
    private final Outbox outbox;
    private final UnitOfWork work;
    private final CampaignResults results;
    private final Clock clock;

    CampaignService(CampaignStore store, IdempotencyKeys keys, Outbox outbox, UnitOfWork work,
                    CampaignResults results, Clock clock) {
        this.store = store;
        this.keys = keys;
        this.outbox = outbox;
        this.work = work;
        this.results = results;
        this.clock = clock;
    }

    /** What a new campaign asks for. {@code pointId} null: every point. */
    public record NewCampaign(BloodType bloodType, UUID pointId, String templateId, int durationDays) {
    }

    /**
     * A campaign created by hand: DRAFT, and its number of donors asked for at once. A repeat with the same key and
     * the same data returns the campaign of the first time and creates nothing.
     *
     * @throws UnknownTemplateException       the template is not one of the catalogue
     * @throws IdempotencyKeyReusedException  the key was used with other data
     * @throws CampaignAlreadyOpenException   another campaign is open for that blood type and point
     * @throws ConcurrentChangeException      another request was writing the same data; repeat
     */
    public Campaign create(String idempotencyKey, NewCampaign command) {
        CampaignTemplate template = CampaignTemplates.find(command.templateId())
                .orElseThrow(UnknownTemplateException::new);
        Definition definition =
                new Definition(command.bloodType(), command.pointId(), template, command.durationDays());
        String fingerprint = command.bloodType() + "|" + command.pointId() + "|" + template.id() + "|"
                + command.durationDays();
        return work.run(() -> {
            Optional<IdempotencyKeys.Entry> used = keys.find(idempotencyKey);
            if (used.isPresent()) {
                if (!used.get().fingerprint().equals(fingerprint)) {
                    throw new IdempotencyKeyReusedException();
                }
                return store.find(used.get().campaignId()).orElseThrow(CampaignNotFoundException::new);
            }
            Instant now = now();
            Campaign campaign = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false, definition, null,
                    UUID.randomUUID(), now);
            keys.save(idempotencyKey, fingerprint, campaign.id(), now);
            store.insert(campaign);
            outbox.append(CampaignMessages.count(campaign));
            return campaign;
        });
    }

    /** What an edit sends. {@code durationDays} null: it does not change. */
    public record EditCampaign(BloodType bloodType, UUID pointId, String templateId, Integer durationDays) {
    }

    /**
     * Changes a campaign that was not launched. With another blood type or point its number is asked for again.
     *
     * @param expectedVersion the version the caller read; empty when what it sent names no version
     * @throws StaleCampaignException       the campaign is at another version
     * @throws CampaignAlreadyOpenException the new blood type and point belong to another open campaign
     */
    public Campaign edit(UUID id, OptionalLong expectedVersion, EditCampaign command) {
        CampaignTemplate template = CampaignTemplates.find(command.templateId())
                .orElseThrow(UnknownTemplateException::new);
        return work.run(() -> {
            Campaign campaign = current(id, expectedVersion);
            Definition definition = new Definition(command.bloodType(), command.pointId(), template,
                    command.durationDays() == null ? campaign.durationDays() : command.durationDays());
            UUID question = UUID.randomUUID();
            Campaign edited = campaign.edit(definition, question);
            store.update(edited);
            if (question.equals(edited.audience().requestId())) {
                outbox.append(CampaignMessages.count(edited));
            }
            return edited;
        });
    }

    /** Asks for the number of donors again. While a count is pending nothing changes. */
    public Campaign recount(UUID id) {
        return work.run(() -> {
            Campaign campaign = get(id);
            Campaign recounting = campaign.recount(UUID.randomUUID());
            if (recounting != campaign) {
                store.update(recounting);
                outbox.append(CampaignMessages.count(recounting));
            }
            return recounting;
        });
    }

    /**
     * Makes a READY campaign ACTIVE, publishes it and asks ms-donors who to invite: between the count and the launch a
     * donor may have withdrawn the permission.
     *
     * @throws ec.yawar.campaigns.domain.InvalidCampaignTransitionException it is not READY
     * @throws ec.yawar.campaigns.domain.CampaignWithoutRecipientsException its number is zero
     */
    public Campaign launch(UUID id, OptionalLong expectedVersion) {
        return work.run(() -> {
            Campaign campaign = current(id, expectedVersion);
            CampaignTemplate template = CampaignTemplates.find(campaign.templateId())
                    .orElseThrow(UnknownTemplateException::new);
            Campaign active = campaign.launch(template, UUID.randomUUID(), now());
            store.update(active);
            outbox.append(CampaignMessages.launched(active));
            outbox.append(CampaignMessages.whoToInvite(active));
            return active;
        });
    }

    public Campaign cancel(UUID id, OptionalLong expectedVersion) {
        return work.run(() -> {
            Campaign cancelled = current(id, expectedVersion).cancel(now());
            store.update(cancelled);
            return cancelled;
        });
    }

    /** Closes an ACTIVE campaign by hand and publishes it with its totals of that moment. */
    public Campaign close(UUID id, OptionalLong expectedVersion) {
        return work.run(() -> {
            Campaign closed = current(id, expectedVersion).close(CloseReason.MANUAL, now());
            store.update(closed);
            outbox.append(CampaignMessages.closed(closed, results.totals(closed.id())));
            return closed;
        });
    }

    /** The campaign, if it is still at the version the caller read. */
    private Campaign current(UUID id, OptionalLong expectedVersion) {
        Campaign campaign = get(id);
        if (expectedVersion.isEmpty() || expectedVersion.getAsLong() != campaign.version()) {
            throw new StaleCampaignException(id);
        }
        return campaign;
    }

    /** @throws CampaignNotFoundException no campaign has that id */
    public Campaign get(UUID id) {
        return store.find(id).orElseThrow(CampaignNotFoundException::new);
    }

    public CampaignStore.Page list(CampaignStore.Filter filter, int page, int size) {
        return store.search(filter, page, size);
    }

    /** The id of the DRAFT, READY or ACTIVE campaign of that blood type and point, if there is one. */
    public Optional<UUID> openCampaign(BloodType bloodType, UUID pointId) {
        return store.findOpen(bloodType, pointId).map(Campaign::id);
    }

    public List<CampaignTemplate> templates() {
        return CampaignTemplates.current();
    }

    /** The database keeps milliseconds: what is returned is what was stored. */
    private Instant now() {
        return clock.instant().truncatedTo(ChronoUnit.MILLIS);
    }
}
