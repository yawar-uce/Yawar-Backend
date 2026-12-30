package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;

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
import ec.yawar.platform.outbox.Outbox;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * The service stops in the middle of a page of a launch (YAW-409): nothing of that page stays but the reservations of
 * its donors, and when the broker delivers the page again every donor gets one invitation, none twice and none lost.
 * The failure is an outbox that refuses one message; the relay is off so the commands stay where they were written.
 */
@TestPropertySource(properties = "yawar.platform.outbox.relay-enabled=false")
class LaunchCrashIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final String SEND_INVITATION = "notifications.send-invitation";

    @MockitoSpyBean Outbox outbox;
    @Autowired CampaignStore store;
    @Autowired List<BaseConsumer> consumers;

    @Test
    void aPageThatFailsHalfwayLeavesNothingHalfDone_andItsNextDeliveryInvitesEachDonorOnce() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = Stream.generate(UUID::randomUUID).limit(200).toList();
        Envelope page = page(campaign, donors);
        AtomicInteger written = new AtomicInteger();
        doAnswer(invocation -> {
            if (written.incrementAndGet() == 120) {
                throw new IllegalStateException("the service stops here");
            }
            return invocation.callRealMethod();
        }).when(outbox).append(any());

        // The platform sends the message to the retry queue: for the broker it was not handled.
        assertThatThrownBy(() -> deliver(page)).isInstanceOf(AmqpRejectAndDontRequeueException.class);

        // No invitation without its command and no command without its invitation: nothing of the page was stored.
        assertThat(all("invitations")).isEmpty();
        assertThat(all("launch_pages")).isEmpty();
        assertThat(all("inbox")).isEmpty();
        assertThat(outboxDocuments(SEND_INVITATION)).isEmpty();
        // Only the reservations stay, and they keep those donors for this launch.
        assertThat(all("contacts")).hasSize(200).allSatisfy(contact ->
                assertThat(contact.getString("launchId")).isEqualTo(campaign.audience().requestId().toString()));
        Campaign meanwhile = active(BloodType.O_NEG, null);
        deliver(page(meanwhile, donors));
        assertThat(store.find(meanwhile.id()).orElseThrow().closeReason()).isEqualTo(CloseReason.NO_RECIPIENTS);

        deliver(page);

        assertThat(invitationsOf(campaign)).hasSize(200)
                .extracting(invitation -> invitation.getString("donorKey")).doesNotHaveDuplicates();
        assertThat(invitationsOf(meanwhile)).isEmpty();
        assertThat(outbox(SEND_INVITATION)).extracting(command -> command.path("donorId").asString())
                .containsExactlyInAnyOrderElementsOf(donors.stream().map(UUID::toString).toList());
        assertThat(all("contacts")).hasSize(200);
        assertThat(all("launch_pages")).filteredOn(stored -> stored.getInteger("recipients") == 200).hasSize(1);
        assertThat(store.find(campaign.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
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

    private List<Document> all(String collection) {
        return mongo.getCollection(collection).find().into(new ArrayList<>());
    }

    private List<Document> invitationsOf(Campaign campaign) {
        return all("invitations").stream()
                .filter(invitation -> invitation.getString("campaignId").equals(campaign.id().toString())).toList();
    }

    /** The whole answer to the launch of that campaign in one page. */
    private Envelope page(Campaign campaign, List<UUID> donorIds) {
        UUID launchId = campaign.audience().requestId();
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", launchId.toString());
        payload.put("mode", "LAUNCH");
        payload.put("total", donorIds.size());
        payload.put("page", 0);
        payload.put("pages", 1);
        ArrayNode ids = payload.putArray("donorIds");
        donorIds.forEach(id -> ids.add(id.toString()));
        return new Envelope(UUID.randomUUID(), "campaigns.audience-resolved", launchId.toString(), 1, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private void deliver(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        consumers.stream().filter(consumer -> "campaigns.commands".equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(new Message(codec.write(envelope), properties));
    }
}
