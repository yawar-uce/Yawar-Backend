package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.LaunchSweep;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.domain.CloseReason;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The sweep finishes what a launch or a cancellation left half done (YAW-409): a campaign that stayed ACTIVE with
 * nobody to invite, and the invitations of a cancelled campaign that still wait. The relay of the outbox is off here,
 * so a command stays where the test left it.
 */
@TestPropertySource(properties = "yawar.platform.outbox.relay-enabled=false")
class LaunchSweepIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final UUID OTHER_POINT = UUID.fromString("1b2c3d4e-5f60-4a7b-8c9d-0e1f2a3b4c5d");
    private static final String SEND_INVITATION = "notifications.send-invitation";

    @Autowired CampaignStore store;
    @Autowired List<BaseConsumer> consumers;
    @Autowired LaunchSweep sweep;

    @Test
    void aCampaignThatTwoSimultaneousPagesLeftActiveAndEmptyIsClosedWithNoRecipients() {
        Campaign invited = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(2);
        deliver(page(invited, 0, 1, donors));
        // Its two pages bring donors who were invited a moment ago. Each page was handled without seeing the other:
        // the first is delivered here, and the second is stored the way its transaction left it.
        Campaign empty = active(BloodType.O_NEG, null);
        deliver(page(empty, 0, 2, donors.subList(0, 1)));
        mongo.insert(new Document("_id", empty.audience().requestId() + ":1")
                .append("launchId", empty.audience().requestId().toString())
                .append("campaignId", empty.id().toString()).append("page", 1).append("pages", 2)
                .append("recipients", 0), "launch_pages");
        // And one whose last page has not arrived: nobody so far, but nobody knows yet.
        Campaign waiting = active(BloodType.O_NEG, OTHER_POINT);
        deliver(page(waiting, 0, 2, donors.subList(1, 2)));
        assertThat(store.find(empty.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
        moveClockTo(NOW.plusSeconds(90));

        LaunchSweep.Result result = sweep.sweep();

        assertThat(result.closed()).isEqualTo(1);
        assertThat(store.find(empty.id())).contains(empty.close(CloseReason.NO_RECIPIENTS, NOW.plusSeconds(90)));
        assertThat(outbox("campaigns.campaign.closed")).singleElement().satisfies(closed -> {
            assertThat(closed.path("campaignId").asString()).isEqualTo(empty.id().toString());
            assertThat(closed.path("closeReason").asString()).isEqualTo("NO_RECIPIENTS");
            assertThat(closed.path("closedAt").asString()).isEqualTo("2090-03-04T15:01:30Z");
        });
        assertThat(store.find(invited.id())).contains(invited);
        assertThat(store.find(waiting.id())).contains(waiting);

        // Again: nothing is left to do.
        assertThat(sweep.sweep()).isEqualTo(new LaunchSweep.Result(0, 0));
        assertThat(outbox("campaigns.campaign.closed")).hasSize(1);
    }

    @Test
    void theInvitationsOfACampaignCancelledInTheLastDayThatStillWaitAreStopped() {
        // Cancelled a day and a second before the sweep: nothing of it waits any more, and it is not looked at.
        Campaign longAgo = active(BloodType.A_POS, POINT);
        deliver(page(longAgo, 0, 1, donors(2)));
        store.update(longAgo.cancel(NOW));
        // Cancelled a day before the sweep, and the service stopped before it took the invitations back.
        Campaign cancelled = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver(page(cancelled, 0, 1, donors));
        store.update(cancelled.cancel(NOW.plusSeconds(1)));
        // And one that goes on.
        Campaign active = active(BloodType.B_POS, POINT);
        deliver(page(active, 0, 1, donors(1)));
        moveClockTo(NOW.plus(Duration.ofDays(1)).plusSeconds(1));

        LaunchSweep.Result result = sweep.sweep();

        assertThat(result).isEqualTo(new LaunchSweep.Result(0, 3));
        assertThat(invitationsOf(cancelled)).hasSize(3)
                .allSatisfy(invitation -> assertThat(invitation.getString("state")).isEqualTo("CANCELLED"));
        assertThat(invitationsOf(longAgo)).hasSize(2)
                .allSatisfy(invitation -> assertThat(invitation.getString("state")).isEqualTo("PENDING"));
        assertThat(invitationsOf(active)).hasSize(1)
                .allSatisfy(invitation -> assertThat(invitation.getString("state")).isEqualTo("PENDING"));
        assertThat(outboxDocuments(SEND_INVITATION)).hasSize(3);
        assertThat(all("contacts")).extracting(contact -> contact.getString("launchId"))
                .containsExactlyInAnyOrder(launch(longAgo), launch(longAgo), launch(active));

        assertThat(sweep.sweep()).isEqualTo(new LaunchSweep.Result(0, 0));
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private Campaign active(BloodType type, UUID pointId) {
        Instant now = clock.instant();
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, TEMPLATE, 14), null, UUID.randomUUID(), now);
        store.insert(draft);
        Campaign ready = draft.counted(draft.audience().requestId(), 9, now);
        store.update(ready);
        Campaign active = ready.launch(TEMPLATE, UUID.randomUUID(), now);
        store.update(active);
        return active;
    }

    private static String launch(Campaign campaign) {
        return campaign.audience().requestId().toString();
    }

    private static List<UUID> donors(int howMany) {
        return Stream.generate(UUID::randomUUID).limit(howMany).toList();
    }

    private List<Document> all(String collection) {
        return mongo.getCollection(collection).find().into(new ArrayList<>());
    }

    private List<Document> invitationsOf(Campaign campaign) {
        return all("invitations").stream()
                .filter(invitation -> invitation.getString("campaignId").equals(campaign.id().toString())).toList();
    }

    private Envelope page(Campaign campaign, int page, int pages, List<UUID> donorIds) {
        UUID launchId = campaign.audience().requestId();
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", launchId.toString());
        payload.put("mode", "LAUNCH");
        payload.put("total", donorIds.size());
        payload.put("page", page);
        payload.put("pages", pages);
        ArrayNode ids = payload.putArray("donorIds");
        donorIds.forEach(id -> ids.add(id.toString()));
        return new Envelope(UUID.randomUUID(), "campaigns.audience-resolved", launchId.toString(), page + 1,
                Instant.now(), 1, "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private void deliver(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        consumers.stream().filter(consumer -> "campaigns.commands".equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(new Message(codec.write(envelope), properties));
    }
}
