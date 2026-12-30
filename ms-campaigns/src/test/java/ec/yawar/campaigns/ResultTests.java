package ec.yawar.campaigns;

import ec.yawar.campaigns.application.port.CampaignResults;
import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What the tests of the results of a campaign share (YAW-411): a campaign that was launched, the donors ms-donors
 * answered with, and the messages of the other services as their contracts write them.
 */
abstract class ResultTests extends AbstractCampaignsIT {

    static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    static final String COMMANDS = "campaigns.commands";
    static final String OUTCOME = "campaigns.invitation-outcome";

    @Autowired CampaignStore store;
    @Autowired CampaignResults results;
    @Autowired List<BaseConsumer> consumers;
    @Autowired Environment environment;

    /** A campaign that was launched now, by hand, for 14 days. */
    Campaign active(BloodType type, UUID pointId) {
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

    /** A campaign with those donors invited: the whole answer of ms-donors arrived in one page. */
    Campaign invited(BloodType type, List<UUID> donors) {
        Campaign campaign = active(type, POINT);
        deliver(COMMANDS, page(campaign, donors));
        return campaign;
    }

    static List<UUID> donors(int howMany) {
        return Stream.generate(UUID::randomUUID).limit(howMany).toList();
    }

    List<Document> all(String collection) {
        return mongo.getCollection(collection).find().into(new ArrayList<>());
    }

    /** The invitation of that donor in that campaign, as it is stored. */
    Document invitation(Campaign campaign, UUID donor) {
        return all("invitations").stream().filter(i -> i.getString("campaignId").equals(campaign.id().toString())
                && key(donor).equals(i.getString("donorKey"))).findFirst().orElseThrow();
    }

    /** By the id it is stored under, which stays when the one that travels is gone. */
    Document invitationStored(String storedId) {
        return all("invitations").stream().filter(i -> i.getString("_id").equals(storedId)).findFirst().orElseThrow();
    }

    String storedId(Campaign campaign, UUID donor) {
        return invitation(campaign, donor).getString("_id");
    }

    /** The id ms-notifications knows the invitation by; it is here only until its outcome arrives. */
    UUID invitationId(Campaign campaign, UUID donor) {
        return UUID.fromString(invitation(campaign, donor).getString("publicId"));
    }

    /** The contact of that donor, or null when the donor is free. */
    Document contact(UUID donor) {
        return all("contacts").stream().filter(c -> c.getString("_id").equals(key(donor))).findFirst().orElse(null);
    }

    String key(UUID id) {
        try {
            String secret = environment.getRequiredProperty("yawar.campaigns.invitations.contact-key");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(id.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
    }

    /** The whole answer to the launch of that campaign in one page. */
    Envelope page(Campaign campaign, List<UUID> donorIds) {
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

    /** How ms-notifications says that an invitation ended, at the instant of the clock of the test. */
    Envelope outcome(UUID invitationId, String outcome) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("invitationId", invitationId.toString());
        payload.put("outcome", outcome);
        return new Envelope(UUID.randomUUID(), OUTCOME, invitationId.toString(), 1, clock.instant(), 1,
                "corr-" + UUID.randomUUID(), UUID.randomUUID().toString(), null, "ms-notifications", payload);
    }

    /** The invitation of that donor ended like that, now. */
    void ended(Campaign campaign, UUID donor, String outcome) {
        deliver(COMMANDS, outcome(invitationId(campaign, donor), outcome));
    }

    Message message(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), properties);
    }

    /** As the listener of that queue receives it, in the thread of the test. */
    void deliver(String queue, Envelope envelope) {
        consumers.stream().filter(consumer -> queue.equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(message(envelope));
    }
}
