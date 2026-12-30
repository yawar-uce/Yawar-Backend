package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignResults.Totals;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.infrastructure.scheduling.InvitationCommandPurgeJob;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.mongodb.core.index.IndexInfo;

/**
 * ms-notifications keeps the id of an invitation next to the donor, so the id may not stay here next to the campaign
 * (YAW-430): an invitation is stored under an id of its own, and the one that travels is dropped with its outcome or
 * after 24 hours.
 */
class InvitationIdIT extends ResultTests {

    private static final Duration A_DAY = Duration.ofHours(24);

    @Autowired InvitationCommandPurgeJob job;

    @Test
    void afterADayTheIdGoes_andALateOutcomeFindsNothing() {
        List<UUID> donors = donors(2);
        Campaign campaign = invited(BloodType.O_NEG, donors);
        List<String> travelling = outboxDocuments("notifications.send-invitation").stream()
                .map(command -> command.getString("aggregateId")).toList();

        assertThat(job.forgetIds(NOW.plus(A_DAY).minusMillis(1))).isZero();
        assertThat(all("invitations")).extracting(invitation -> invitation.getString("publicId"))
                .containsExactlyInAnyOrderElementsOf(travelling);

        assertThat(job.forgetIds(NOW.plus(A_DAY))).isEqualTo(2);
        assertThat(job.forgetIds(NOW.plus(A_DAY))).isZero();

        assertThat(all("invitations")).hasSize(2).allSatisfy(invitation -> {
            assertThat(invitation.keySet()).containsExactlyInAnyOrder("_id", "publicId", "campaignId", "donorKey",
                    "state", "createdAt");
            assertThat(invitation.get("publicId")).isNull();
            assertThat(invitation.getString("state")).isEqualTo("PENDING");
            assertThat(travelling).noneMatch(invitation.toJson()::contains);
        });
        // Nobody can tell any more which invitation this outcome was of: it stays pending for ever.
        moveClockTo(NOW.plus(A_DAY).plusSeconds(5));
        deliver(COMMANDS, outcome(UUID.fromString(travelling.get(0)), "SENT"));
        assertThat(results.totals(campaign.id())).isEqualTo(new Totals(2, 2, 0, 0, 0, 0));
    }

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
