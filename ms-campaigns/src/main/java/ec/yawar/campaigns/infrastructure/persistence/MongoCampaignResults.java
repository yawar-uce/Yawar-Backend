package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.aggregation.Aggregation.group;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.match;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.newAggregation;
import static org.springframework.data.mongodb.core.query.Criteria.where;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.domain.InvitationState;
import java.util.EnumMap;
import java.util.Map;
import java.util.UUID;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/** Counts the invitations of a campaign by where they are (index {@code ix_invitation_campaign_state}). */
@Repository
class MongoCampaignResults implements CampaignResults {

    private final MongoTemplate mongo;

    MongoCampaignResults(MongoTemplate mongo) {
        this.mongo = mongo;
    }

    @Override
    public Totals totals(UUID campaignId) {
        Map<InvitationState, Integer> byState = new EnumMap<>(InvitationState.class);
        mongo.aggregate(newAggregation(match(where("campaignId").is(campaignId.toString())),
                        group("state").count().as("invitations")), MongoInvitations.COLLECTION, Document.class)
                .forEach(group -> byState.put(InvitationState.valueOf(group.getString("_id")),
                        group.getInteger("invitations")));
        int recipients = byState.values().stream().mapToInt(Integer::intValue).sum();
        int pending = byState.getOrDefault(InvitationState.PENDING, 0);
        int invited = byState.getOrDefault(InvitationState.SENT, 0);
        return new Totals(recipients, pending, invited, recipients - pending - invited, 0, 0);
    }
}
