package ec.yawar.campaigns.infrastructure.persistence;

import static org.springframework.data.mongodb.core.aggregation.Aggregation.group;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.lookup;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.match;
import static org.springframework.data.mongodb.core.aggregation.Aggregation.newAggregation;
import static org.springframework.data.mongodb.core.query.Criteria.where;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.domain.AppointmentTrack;
import ec.yawar.campaigns.domain.InvitationState;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.bson.Document;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Repository;

/**
 * Counts the invitations of a campaign by where they are (index {@code ix_invitation_campaign_state}) and the
 * appointments that count for it (index {@code ix_appointment_campaign_state}): invited donors with one that is
 * live, and the donations among them.
 */
@Repository
class MongoCampaignResults implements CampaignResults {

    private static final String BOOKED = AppointmentTrack.State.BOOKED.name();
    private static final String DONATED = AppointmentTrack.State.DONATED.name();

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
        // The appointments that are live and count for this campaign, of invitations that went out.
        Set<String> donors = new HashSet<>();
        int donations = 0;
        for (Document appointment : mongo.aggregate(newAggregation(
                // Only a booking attributes an appointment, so what names a campaign was booked.
                match(where("campaignId").is(campaignId.toString()).and("state").in(BOOKED, DONATED)),
                lookup(MongoInvitations.COLLECTION, "invitationId", "_id", "invitation"),
                match(where("invitation.state").is(InvitationState.SENT.name()))),
                MongoAppointments.COLLECTION, Document.class)) {
            donors.add(appointment.getString("invitationId"));
            if (DONATED.equals(appointment.getString("state"))) {
                donations++;
            }
        }
        return new Totals(recipients, pending, invited, recipients - pending - invited, donors.size(), donations);
    }
}
