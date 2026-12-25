package ec.yawar.campaigns.application.port;

import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.CampaignStatus;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Where the campaigns live. The two rules that must hold under concurrency are kept by the database, not by a read
 * before the write: one open campaign per blood type and point (a unique index), and no lost update (the version).
 */
public interface CampaignStore {

    /**
     * @throws ec.yawar.campaigns.application.CampaignAlreadyOpenException another one is open for that type and point
     */
    void insert(Campaign campaign);

    /**
     * Replaces the stored campaign, which must still be at {@code campaign.version() - 1}.
     *
     * @throws ec.yawar.campaigns.application.StaleCampaignException       it changed in between (or does not exist)
     * @throws ec.yawar.campaigns.application.CampaignAlreadyOpenException the new type and point belong to another one
     */
    void update(Campaign campaign);

    Optional<Campaign> find(UUID id);

    /** The DRAFT, READY or ACTIVE campaign of that type and point ({@code pointId} null: every point), if any. */
    Optional<Campaign> findOpen(BloodType bloodType, UUID pointId);

    /** The campaign whose question in flight is this one. */
    Optional<Campaign> findByAudienceRequest(UUID requestId);

    /** When the last campaign of that type and point was closed or cancelled. */
    Optional<Instant> lastEndedAt(BloodType bloodType, UUID pointId);

    /** The newest first, then by id. */
    Page search(Filter filter, int page, int size);

    /** ACTIVE campaigns whose last day has passed at {@code now}, the oldest first. */
    List<Campaign> expired(Instant now, int limit);

    /** CANCELLED campaigns that had been launched, cancelled at {@code since} or later, the last one first. */
    List<Campaign> cancelledAfterLaunch(Instant since, int limit);

    /** The campaigns closed or cancelled at that instant or before whose contacts were not erased yet, oldest first. */
    List<UUID> endedWithContacts(Instant notAfter, int limit);

    /** Notes that the contacts of a campaign were erased. It is not a change of the campaign: no new version. */
    void contactsErased(UUID id, Instant at);

    /**
     * Every member is optional (null: any). {@code pointId} selects the campaigns of that point only, never the ones
     * for every point.
     */
    record Filter(CampaignStatus status, BloodType bloodType, UUID pointId) {

        public static Filter none() {
            return new Filter(null, null, null);
        }
    }

    /** @param total campaigns that match the filter, in every page */
    record Page(List<Campaign> items, long total) {
    }
}
