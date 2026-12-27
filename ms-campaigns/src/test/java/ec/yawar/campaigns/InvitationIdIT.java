package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.data.mongodb.core.index.IndexInfo;

/**
 * ms-notifications keeps the id of an invitation next to the donor, so the id may not stay here next to the campaign
 * (YAW-430): an invitation is stored under an id of its own, and the one that travels is dropped with its outcome or
 * after 24 hours.
 */
class InvitationIdIT extends ResultTests {

    @Test
    void anInvitationIsStoredUnderAnIdThatNeverTravels() {
        List<UUID> donors = donors(3);

        invited(BloodType.O_NEG, donors);

        List<String> travelling = outboxDocuments("notifications.send-invitation").stream()
                .map(command -> command.getString("aggregateId")).toList();
        assertThat(all("invitations")).hasSize(3).allSatisfy(invitation -> {
            assertThat(travelling).doesNotContain(invitation.getString("_id"));
            assertThat(UUID.fromString(invitation.getString("_id")).version()).isEqualTo(4);
        }).extracting(invitation -> invitation.getString("publicId")).containsExactlyInAnyOrderElementsOf(travelling);
        for (Document command : all("outbox")) {
            all("invitations").forEach(invitation ->
                    assertThat(command.toJson()).doesNotContain(invitation.getString("_id")));
        }
        assertThat(mongo.indexOps("invitations").getIndexInfo())
                .filteredOn(index -> index.getName().equals("uq_invitation_public_id")).singleElement()
                .matches(IndexInfo::isUnique);
    }

    @Test
    void theOutcomeTakesTheIdAway_andKeepsNoTimeOfItsOwn() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        UUID travelling = UUID.fromString(outboxDocuments("notifications.send-invitation").get(0)
                .getString("aggregateId"));
        Instant sent = NOW.plus(Duration.ofHours(2)).plusMillis(123);
        moveClockTo(sent);
        Envelope outcome = outcome(travelling, "SENT");

        deliver(COMMANDS, outcome);
        deliver(COMMANDS, outcome(travelling, "FAILED"));

        assertThat(all("invitations")).filteredOn(invitation -> "SENT".equals(invitation.getString("state")))
                .singleElement().satisfies(invitation -> {
                    assertThat(invitation.keySet()).containsExactlyInAnyOrder("_id", "publicId", "campaignId",
                            "donorKey", "state", "createdAt");
                    assertThat(invitation.get("publicId")).isNull();
                });
        assertThat(all("invitations")).allSatisfy(invitation ->
                assertThat(invitation.toJson()).doesNotContain(travelling.toString()));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 1, 1, 0, 0, 0));
    }
}
