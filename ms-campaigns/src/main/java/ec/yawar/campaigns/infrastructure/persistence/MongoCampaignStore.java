package ec.yawar.campaigns.infrastructure.persistence;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** The campaigns in the collection {@code campaigns}. */
@Repository
public class MongoCampaignStore implements CampaignStore {

    public static final String COLLECTION = "campaigns";
    /** One open campaign per blood type and point. */
    public static final String OPEN_INDEX = "uq_campaign_open";

    private final MongoTemplate mongo;

    MongoCampaignStore(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public void insert(Campaign campaign) {
    }

    @Override
    public void update(Campaign campaign) {
    }

    @Override
    public Optional<Campaign> find(UUID id) {
        return Optional.empty();
    }

    @Override
    public Optional<Campaign> findOpen(BloodType bloodType, UUID pointId) {
        return Optional.empty();
    }

    @Override
    public Optional<Campaign> findByAudienceRequest(UUID requestId) {
        return Optional.empty();
    }

    @Override
    public Optional<Instant> lastEndedAt(BloodType bloodType, UUID pointId) {
        return Optional.empty();
    }

    @Override
    public Page search(Filter filter, int page, int size) {
        return new Page(List.of(), 0);
    }

    @Override
    public List<Campaign> expired(Instant now, int limit) {
        return List.of();
    }
}
