package ec.yawar.campaigns;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.set;
import static com.mongodb.client.model.Updates.unset;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.infrastructure.scheduling.InvitationCommandPurgeJob;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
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
 * The commands {@code notifications.send-invitation} are the only place of this service that holds donor ids, and they
 * are deleted half an hour after they left (YAW-409): with the purge every 10 minutes, no id outlives the hour. The
 * relay of the outbox is off here: the test marks a command as published the way the relay marks it, at the instant
 * it chooses.
 */
@TestPropertySource(properties = "yawar.platform.outbox.relay-enabled=false")
class InvitationPurgeIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final String SEND_INVITATION = "notifications.send-invitation";
    private static final Duration HALF_AN_HOUR = Duration.ofMinutes(30);
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @Autowired CampaignStore store;
    @Autowired List<BaseConsumer> consumers;
    @Autowired InvitationCommandPurgeJob purge;

    @Test
    void aCommandIsDeletedHalfAnHourAfterItLeft_andOneThatStillWaitsStays() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver("campaigns.commands", page(campaign, 0, 1, donors));
        markAsPublished(commandFor(donors.get(0)), NOW);
        markAsPublished(commandFor(donors.get(1)), NOW.plusSeconds(1));

        assertThat(purge.purge(NOW.plus(HALF_AN_HOUR).minusMillis(1))).isZero();
        assertThat(waitingOrPublished()).containsExactlyInAnyOrderElementsOf(texts(donors));

        assertThat(purge.purge(NOW.plus(HALF_AN_HOUR))).isEqualTo(1);
        assertThat(waitingOrPublished()).containsExactlyInAnyOrderElementsOf(texts(donors.subList(1, 3)));

        assertThat(purge.purge(NOW.plus(HALF_AN_HOUR).plusSeconds(1))).isEqualTo(1);
        // The one that never left is still owed to ms-notifications, however long it waits.
        assertThat(purge.purge(NOW.plus(Duration.ofDays(365)))).isZero();
        assertThat(waitingOrPublished()).containsExactly(donors.get(2).toString());
        // The invitations are what counts, and they stay.
        assertThat(all("invitations")).hasSize(3);
    }

    @Test
    void theOtherMessagesKeepTheRetentionOfThePlatform() {
        Campaign first = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(2);
        deliver("campaigns.commands", page(first, 0, 1, donors));
        // Nobody is left for this one: it closes and publishes an event, which holds no donor.
        Campaign second = active(BloodType.O_NEG, null);
        deliver("campaigns.commands", page(second, 0, 1, donors));
        all("outbox").forEach(message -> markAsPublished(message, NOW));

        assertThat(purge.purge(NOW.plus(HALF_AN_HOUR))).isEqualTo(2);

        assertThat(all("outbox")).extracting(message -> message.getString("eventType"))
                .containsExactly("campaigns.campaign.closed");
    }

    @Test
    void afterThePurgeNoDocumentOfTheWholeDatabaseHoldsTheIdOfADonor() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(350);
        deliver("campaigns.commands", page(campaign, 1, 2, donors.subList(200, 350)));
        deliver("campaigns.commands", page(campaign, 0, 2, donors.subList(0, 200)));
        deliver("campaigns.donors", consentRevoked(donors.get(7)));
        outboxDocuments(SEND_INVITATION).forEach(command -> markAsPublished(command, NOW));
        assertThat(mongo.getCollectionNames())
                .contains("campaigns", "invitations", "contacts", "launch_pages", "outbox", "inbox");
        // While the commands wait for the purge the ids are there, and this search finds them.
        assertThat(uuidsInTheWholeDatabase()).containsAll(texts(donors));

        assertThat(purge.purge(NOW.plus(HALF_AN_HOUR))).isEqualTo(350);

        assertThat(uuidsInTheWholeDatabase()).doesNotContainAnyElementsOf(texts(donors));
        assertThat(all("invitations")).hasSize(350);
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    /** Every UUID written anywhere in any document of any collection, also inside the JSON texts of the outbox. */
    private Set<String> uuidsInTheWholeDatabase() {
        Set<String> found = new TreeSet<>();
        for (String collection : mongo.getCollectionNames()) {
            for (Document document : all(collection)) {
                Matcher matcher = UUID_TEXT.matcher(document.toJson());
                while (matcher.find()) {
                    found.add(matcher.group().toLowerCase());
                }
            }
        }
        return found;
    }

    private List<String> waitingOrPublished() {
        return outboxDocuments(SEND_INVITATION).stream().map(InvitationPurgeIT::donorOf).toList();
    }

    private static List<String> texts(List<UUID> ids) {
        return ids.stream().map(UUID::toString).toList();
    }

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

    private static List<UUID> donors(int howMany) {
        return Stream.generate(UUID::randomUUID).limit(howMany).toList();
    }

    private List<Document> all(String collection) {
        return mongo.getCollection(collection).find().into(new ArrayList<>());
    }

    private static String donorOf(Document command) {
        return JSON.readTree(command.getString("payload")).path("donorId").asString();
    }

    private Document commandFor(UUID donor) {
        return outboxDocuments(SEND_INVITATION).stream().filter(command -> donorOf(command).equals(donor.toString()))
                .findFirst().orElseThrow();
    }

    /** What the relay does to a message once the broker confirmed it. */
    private void markAsPublished(Document message, Instant when) {
        mongo.getCollection("outbox").updateOne(eq("_id", message.getString("_id")),
                combine(unset("pending"), set("publishedAt", Date.from(when))));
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

    private Envelope consentRevoked(UUID donorId) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("donorId", donorId.toString());
        payload.put("purpose", "COMMUNICATIONS");
        payload.put("revokedAt", "2090-03-04T15:00:00Z");
        return new Envelope(UUID.randomUUID(), "donors.consent.revoked", donorId.toString(), 7, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private void deliver(String queue, Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        consumers.stream().filter(consumer -> queue.equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(new Message(codec.write(envelope), properties));
    }
}
