package ec.yawar.campaigns;

import static com.mongodb.client.model.Filters.eq;
import static com.mongodb.client.model.Updates.combine;
import static com.mongodb.client.model.Updates.set;
import static com.mongodb.client.model.Updates.unset;
import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.campaigns.application.CampaignService;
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
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * What stops an invitation and what erases a donor (YAW-409): cancelling an active campaign takes back the invitations
 * that have not left, and a donor who withdraws the permission disappears from what this service keeps. The relay of
 * the outbox is off here, so a command stays where the test left it: waiting, or marked as published by the test the
 * way the relay marks it.
 */
@TestPropertySource(properties = "yawar.platform.outbox.relay-enabled=false")
class StopAndForgetIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final String SEND_INVITATION = "notifications.send-invitation";

    @Autowired CampaignStore store;
    @Autowired CampaignService campaigns;
    @Autowired List<BaseConsumer> consumers;
    @Autowired Environment environment;

    // --- cancelling ------------------------------------------------------------------------------------------------

    @Test
    void cancellingAnActiveCampaignStopsTheInvitationsThatHaveNotLeft() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(5);
        deliver("campaigns.commands", page(campaign, donors));
        List<UUID> left = donors.subList(0, 2);
        left.forEach(donor -> markAsPublished(commandFor(donor)));
        moveClockTo(NOW.plusSeconds(20));

        Campaign cancelled = campaigns.cancel(campaign.id(), OptionalLong.of(campaign.version()));

        assertThat(cancelled.status()).isEqualTo(CampaignStatus.CANCELLED);
        // The commands that waited are gone, with the ids they held; the ones that left are as they were.
        assertThat(outboxDocuments(SEND_INVITATION)).extracting(StopAndForgetIT::donorOf)
                .containsExactlyInAnyOrderElementsOf(left.stream().map(UUID::toString).toList());
        assertThat(all("invitations")).hasSize(5);
        assertThat(all("invitations")).filteredOn(invitation -> "PENDING".equals(invitation.getString("state")))
                .extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(left.stream().map(this::key).toList());
        assertThat(all("invitations")).filteredOn(invitation -> "CANCELLED".equals(invitation.getString("state")))
                .extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(donors.subList(2, 5).stream().map(this::key).toList());
        // Whoever was not invited is free for another campaign at once; whoever was, waits the 30 days.
        assertThat(all("contacts")).extracting(contact -> contact.getString("_id"))
                .containsExactlyInAnyOrderElementsOf(left.stream().map(this::key).toList());
        Campaign next = active(BloodType.O_NEG, null);
        deliver("campaigns.commands", page(next, donors));
        assertThat(invitationsOf(next)).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(donors.subList(2, 5).stream().map(this::key).toList());
    }

    @Test
    void aCommandTheRelayIsPublishingRightNowIsLeftAlone() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver("campaigns.commands", page(campaign, donors));
        // What the relay writes on the messages it took, until the broker confirms them.
        mongo.getCollection("outbox").updateOne(eq("_id", commandFor(donors.get(0)).getString("_id")),
                combine(set("leaseOwner", "another-relay"), set("leaseUntil", Date.from(NOW.plusSeconds(30)))));

        campaigns.cancel(campaign.id(), OptionalLong.of(campaign.version()));

        assertThat(outboxDocuments(SEND_INVITATION)).extracting(StopAndForgetIT::donorOf)
                .containsExactly(donors.get(0).toString());
        assertThat(all("invitations")).filteredOn(invitation -> "PENDING".equals(invitation.getString("state")))
                .extracting(invitation -> invitation.getString("donorKey")).containsExactly(key(donors.get(0)));
        assertThat(all("contacts")).extracting(contact -> contact.getString("_id")).containsExactly(key(donors.get(0)));
    }

    @Test
    void cancellingOneCampaignDoesNotStopTheInvitationsOfAnother() {
        Campaign cancelled = active(BloodType.O_NEG, POINT);
        Campaign other = active(BloodType.A_POS, POINT);
        deliver("campaigns.commands", page(cancelled, donors(2)));
        List<UUID> donorsOfTheOther = donors(2);
        deliver("campaigns.commands", page(other, donorsOfTheOther));

        campaigns.cancel(cancelled.id(), OptionalLong.of(cancelled.version()));

        assertThat(invitationsOf(cancelled)).hasSize(2)
                .allSatisfy(invitation -> assertThat(invitation.getString("state")).isEqualTo("CANCELLED"));
        assertThat(invitationsOf(other)).hasSize(2)
                .allSatisfy(invitation -> assertThat(invitation.getString("state")).isEqualTo("PENDING"));
        assertThat(outboxDocuments(SEND_INVITATION)).extracting(StopAndForgetIT::donorOf)
                .containsExactlyInAnyOrderElementsOf(donorsOfTheOther.stream().map(UUID::toString).toList());
        assertThat(all("contacts")).hasSize(2);
    }

    // --- a donor withdraws the permission --------------------------------------------------------------------------

    @Test
    void aDonorWhoWithdrawsThePermissionToBeContactedIsErased_andTheInvitationStillCounts() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver("campaigns.commands", page(campaign, donors));
        Envelope revoked = consentRevoked(donors.get(0), "COMMUNICATIONS");

        deliver("campaigns.donors", revoked);
        deliver("campaigns.donors", revoked);

        assertThat(all("contacts")).extracting(contact -> contact.getString("_id"))
                .containsExactlyInAnyOrder(key(donors.get(1)), key(donors.get(2)));
        assertThat(all("invitations")).hasSize(3);
        assertThat(all("invitations")).filteredOn(invitation -> invitation.containsKey("donorKey"))
                .extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrder(key(donors.get(1)), key(donors.get(2)));
        for (String collection : List.of("contacts", "invitations", "launch_pages", "campaigns", "inbox")) {
            for (Document document : all(collection)) {
                assertThat(document.toJson()).doesNotContain(key(donors.get(0)), donors.get(0).toString());
            }
        }
    }

    @Test
    void deletingTheAccountErasesTheDonorToo_andAnyOtherPurposeChangesNothing() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver("campaigns.commands", page(campaign, donors));

        deliver("campaigns.donors", consentRevoked(donors.get(1), "DATA_PROCESSING"));
        // A purpose this service does not know yet is not a reason to forget anybody.
        deliver("campaigns.donors", consentRevoked(donors.get(2), "RESEARCH"));
        deliver("campaigns.donors", consentRevoked(UUID.randomUUID(), "COMMUNICATIONS"));

        assertThat(all("contacts")).extracting(contact -> contact.getString("_id"))
                .containsExactlyInAnyOrder(key(donors.get(0)), key(donors.get(2)));
        assertThat(all("invitations")).filteredOn(invitation -> invitation.containsKey("donorKey"))
                .extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrder(key(donors.get(0)), key(donors.get(2)));
    }

    @Test
    void theRevocationPublishedByMsDonorsArrivesThroughTheBroker() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(2);
        deliver("campaigns.commands", page(campaign, donors));

        rabbit.send("yawar.events", "donors.consent.revoked", message(consentRevoked(donors.get(1), "COMMUNICATIONS")));

        long deadline = System.nanoTime() + PATIENCE.toNanos();
        while (all("contacts").size() != 1 && System.nanoTime() < deadline) {
            pause();
        }
        assertThat(all("contacts")).extracting(contact -> contact.getString("_id")).containsExactly(key(donors.get(0)));
    }

    @Test
    void aRevocationThatBreaksItsContractIsDeadLetteredAtOnce() {
        Envelope withoutDonor = consentRevoked(UUID.randomUUID(), "COMMUNICATIONS");
        ((ObjectNode) withoutDonor.payload()).remove("donorId");
        Envelope withoutPurpose = consentRevoked(UUID.randomUUID(), "COMMUNICATIONS");
        ((ObjectNode) withoutPurpose.payload()).remove("purpose");
        Envelope withAnIdThatIsNotOne = consentRevoked(UUID.randomUUID(), "COMMUNICATIONS");
        ((ObjectNode) withAnIdThatIsNotOne.payload()).put("donorId", "someone");
        while (rabbit.receive("campaigns.donors.dlq", 100) != null) {
            // left by an earlier test
        }

        List<Envelope> broken = List.of(withoutDonor, withoutPurpose, withAnIdThatIsNotOne);
        broken.forEach(envelope -> deliver("campaigns.donors", envelope));

        List<UUID> dead = new ArrayList<>();
        for (Message message = rabbit.receive("campaigns.donors.dlq", 2000); message != null;
                message = rabbit.receive("campaigns.donors.dlq", 500)) {
            dead.add(codec.read(message.getBody()).eventId());
        }
        assertThat(dead).containsExactlyInAnyOrderElementsOf(broken.stream().map(Envelope::eventId).toList());
    }

    // --- the event of a campaign never shares a conversation with donors -------------------------------------------

    @Test
    void theCloseOfACampaignWithNobodyLeftSharesNothingWithThePageThatBroughtTheDonors() {
        Campaign first = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(2);
        deliver("campaigns.commands", page(first, donors));
        Campaign second = active(BloodType.O_NEG, null);
        Envelope page = page(second, donors);

        deliver("campaigns.commands", page);

        assertThat(store.find(second.id()).orElseThrow().closeReason()).isEqualTo(CloseReason.NO_RECIPIENTS);
        Document closed = outboxDocuments("campaigns.campaign.closed").get(0);
        JsonNode trace = JSON.readTree(closed.getString("traceContext"));
        assertThat(trace.path("correlationId").asString()).isNotEmpty().isNotEqualTo(page.correlationId());
        assertThat(trace.path("causationId").isNull() || trace.path("causationId").isMissingNode()).isTrue();
        assertThat(closed.toJson()).doesNotContain(page.eventId().toString(), page.correlationId());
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

    private static String donorOf(Document command) {
        return JSON.readTree(command.getString("payload")).path("donorId").asString();
    }

    private Document commandFor(UUID donor) {
        return outboxDocuments(SEND_INVITATION).stream().filter(command -> donorOf(command).equals(donor.toString()))
                .findFirst().orElseThrow();
    }

    /** What the relay does to a message once the broker confirmed it. */
    private void markAsPublished(Document command) {
        mongo.getCollection("outbox").updateOne(eq("_id", command.getString("_id")),
                combine(unset("pending"), set("publishedAt", Date.from(clock.instant()))));
    }

    private String key(UUID donorId) {
        try {
            String secret = environment.getRequiredProperty("yawar.campaigns.invitations.contact-key");
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(donorId.toString().getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.GeneralSecurityException e) {
            throw new IllegalStateException(e);
        }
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

    private Envelope consentRevoked(UUID donorId, String purpose) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("donorId", donorId.toString());
        payload.put("purpose", purpose);
        payload.put("revokedAt", "2090-03-04T15:00:00Z");
        return new Envelope(UUID.randomUUID(), "donors.consent.revoked", donorId.toString(), 7, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private Message message(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), properties);
    }

    private void deliver(String queue, Envelope envelope) {
        consumers.stream().filter(consumer -> queue.equals(consumer.queue())).findFirst().orElseThrow()
                .onMessage(message(envelope));
    }

    private static void pause() {
        try {
            Thread.sleep(100);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(e);
        }
    }
}
