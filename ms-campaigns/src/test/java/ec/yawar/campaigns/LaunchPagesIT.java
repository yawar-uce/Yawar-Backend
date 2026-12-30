package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;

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
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.bson.Document;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.env.Environment;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * At the launch ms-donors answers with the donors, in pages (YAW-409). Each donor nobody invited in the last 30 days
 * gets one invitation: kept by a keyed hash and never by id, and handed to ms-notifications in a message that names
 * neither the campaign nor the blood type. Against the real MongoDB and RabbitMQ; ms-donors is played by the test.
 */
class LaunchPagesIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final Duration THIRTY_DAYS = Duration.ofDays(30);

    @Autowired CampaignStore store;
    @Autowired List<BaseConsumer> consumers;
    @Autowired Environment environment;

    // --- one page --------------------------------------------------------------------------------------------------

    @Test
    void aPageBecomesOnePendingInvitationPerDonor_keptByKeyAndNeverById() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);

        deliver(page(launchOf(campaign), 0, 1, donors));

        List<Document> invitations = all("invitations");
        assertThat(invitations).hasSize(3).allSatisfy(invitation -> {
            assertThat(invitation.keySet()).containsExactlyInAnyOrder("_id", "publicId", "campaignId", "donorKey",
                    "state", "createdAt");
            assertThat(UUID.fromString(invitation.getString("_id"))).isNotNull();
            assertThat(invitation.getString("campaignId")).isEqualTo(campaign.id().toString());
            assertThat(invitation.getString("state")).isEqualTo("PENDING");
            assertThat(invitation.getDate("createdAt")).isEqualTo(Date.from(NOW));
        });
        assertThat(invitations).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(donors.stream().map(this::key).toList());
        assertThat(all("contacts")).hasSize(3).allSatisfy(contact -> {
            assertThat(contact.keySet()).containsExactlyInAnyOrder("_id", "launchId", "reservedAt", "freeAt");
            assertThat(contact.getString("launchId")).isEqualTo(launchOf(campaign).toString());
            assertThat(contact.getDate("reservedAt")).isEqualTo(Date.from(NOW));
            assertThat(contact.getDate("freeAt")).isEqualTo(Date.from(NOW.plus(THIRTY_DAYS)));
        }).extracting(contact -> contact.getString("_id"))
                .containsExactlyInAnyOrderElementsOf(donors.stream().map(this::key).toList());
        assertThat(all("launch_pages")).singleElement().isEqualTo(new Document("_id", launchOf(campaign) + ":0")
                .append("launchId", launchOf(campaign).toString()).append("campaignId", campaign.id().toString())
                .append("page", 0).append("pages", 1).append("recipients", 3));
        assertThat(store.find(campaign.id())).contains(campaign);
        // What is kept never holds the id of a donor.
        for (String collection : List.of("invitations", "contacts", "launch_pages", "campaigns")) {
            for (Document document : all(collection)) {
                assertThat(document.toJson()).doesNotContain(donors.stream().map(UUID::toString).toList());
            }
        }
    }

    @Test
    void eachInvitationLeavesAsACommandThatNamesNeitherTheCampaignNorTheBloodType() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        Envelope page = page(launchOf(campaign), 0, 1, donors);

        deliver(page);

        List<Document> commands = outboxDocuments("notifications.send-invitation");
        assertThat(commands).hasSize(3);
        List<String> invitationIds = all("invitations").stream().map(invitation -> invitation.getString("publicId"))
                .toList();
        List<String> sentTo = new ArrayList<>();
        List<String> conversations = new ArrayList<>();
        for (Document command : commands) {
            assertThat(command.getString("exchange")).isEqualTo("yawar.commands");
            assertThat(command.getString("routingKey")).isEqualTo("notifications.send-invitation");
            assertThat(command.getString("aggregateType")).isEqualTo("invitation");
            assertThat(((Number) command.get("aggregateVersion")).longValue()).isEqualTo(1);
            JsonNode payload = JSON.readTree(command.getString("payload"));
            assertThat(payload.propertyNames()).containsExactlyInAnyOrder("invitationId", "donorId", "subject", "body");
            assertThat(payload.path("invitationId").asString()).isEqualTo(command.getString("aggregateId"))
                    .isIn(invitationIds);
            assertThat(payload.path("subject").asString()).isEqualTo(TEMPLATE.subject());
            assertThat(payload.path("body").asString()).isEqualTo(TEMPLATE.body());
            sentTo.add(payload.path("donorId").asString());
            JsonNode trace = JSON.readTree(command.getString("traceContext"));
            conversations.add(trace.path("correlationId").asString());
            // No cause: nothing joins this message to the launch.
            assertThat(trace.path("causationId").isNull() || trace.path("causationId").isMissingNode()).isTrue();
            assertThat(command.toJson()).doesNotContain(campaign.id().toString(), launchOf(campaign).toString(),
                    "O_NEG", POINT.toString(), page.correlationId(), page.eventId().toString());
        }
        assertThat(sentTo).containsExactlyInAnyOrderElementsOf(donors.stream().map(UUID::toString).toList());
        // A conversation of its own for each donor.
        assertThat(conversations).doesNotHaveDuplicates().doesNotContain("", page.correlationId());
    }

    // --- at least once, in any order -------------------------------------------------------------------------------

    @Test
    void theSamePageAgainInvitesNobodyTwice() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        Envelope page = page(launchOf(campaign), 0, 1, donors);

        deliver(page);
        deliver(page);
        // ms-donors answered the same question again: another message, the same page.
        deliver(page(launchOf(campaign), 0, 1, donors));

        assertThat(all("invitations")).hasSize(3);
        assertThat(outboxDocuments("notifications.send-invitation")).hasSize(3);
        assertThat(all("launch_pages")).hasSize(1);
    }

    @Test
    void thePagesMayArriveInAnyOrder() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(6);

        deliver(page(launchOf(campaign), 2, 3, donors.subList(4, 6)));
        deliver(page(launchOf(campaign), 0, 3, donors.subList(0, 2)));
        deliver(page(launchOf(campaign), 1, 3, donors.subList(2, 4)));

        assertThat(all("invitations")).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(donors.stream().map(this::key).toList());
        assertThat(all("launch_pages")).hasSize(3);
        assertThat(store.find(campaign.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
    }

    // --- one invitation every 30 days ------------------------------------------------------------------------------

    @Test
    void aDonorInvitedLessThan30DaysAgoIsLeftOut_andInvitedAgainOnceTheyPass() {
        Campaign first = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(3);
        deliver(page(launchOf(first), 0, 1, donors.subList(0, 2)));

        moveClockTo(NOW.plus(THIRTY_DAYS).minusSeconds(1));
        Campaign second = active(BloodType.O_NEG, null);
        deliver(page(launchOf(second), 0, 1, List.of(donors.get(0), donors.get(2))));

        assertThat(invitationsOf(second)).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactly(key(donors.get(2)));
        assertThat(all("launch_pages")).filteredOn(page -> page.getString("campaignId").equals(second.id().toString()))
                .singleElement().satisfies(page -> assertThat(page.getInteger("recipients")).isEqualTo(1));

        moveClockTo(NOW.plus(THIRTY_DAYS));
        Campaign third = active(BloodType.O_POS, POINT);
        deliver(page(launchOf(third), 0, 1, List.of(donors.get(0), donors.get(2))));

        assertThat(invitationsOf(third)).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactly(key(donors.get(0)));
        Document contact = all("contacts").stream().filter(c -> c.getString("_id").equals(key(donors.get(0))))
                .findFirst().orElseThrow();
        assertThat(contact.getString("launchId")).isEqualTo(launchOf(third).toString());
        assertThat(contact.getDate("freeAt")).isEqualTo(Date.from(NOW.plus(THIRTY_DAYS).plus(THIRTY_DAYS)));
        assertThat(all("contacts")).hasSize(3);
    }

    @Test
    void twoCampaignsLaunchedAtOnceInviteEachDonorOnce() throws Exception {
        Campaign onePoint = active(BloodType.O_NEG, POINT);
        Campaign everyPoint = active(BloodType.O_NEG, null);
        List<UUID> donors = donors(200);
        CyclicBarrier together = new CyclicBarrier(2);
        List<Callable<Void>> deliveries = Stream.of(onePoint, everyPoint).<Callable<Void>>map(campaign -> () -> {
            Envelope page = page(launchOf(campaign), 0, 1, donors);
            together.await();
            deliver(page);
            return null;
        }).toList();
        try (ExecutorService pool = Executors.newFixedThreadPool(2)) {
            for (Future<Void> delivery : pool.invokeAll(deliveries)) {
                delivery.get();
            }
        }

        assertThat(all("invitations")).hasSize(200).extracting(invitation -> invitation.getString("donorKey"))
                .containsExactlyInAnyOrderElementsOf(donors.stream().map(this::key).toList());
        assertThat(outboxDocuments("notifications.send-invitation")).hasSize(200);
        assertThat(all("contacts")).hasSize(200);
        assertThat(all("launch_pages")).hasSize(2);
        assertThat(all("launch_pages").stream().mapToInt(page -> page.getInteger("recipients")).sum()).isEqualTo(200);
    }

    // --- nobody left -----------------------------------------------------------------------------------------------

    @Test
    void whenTheAnswerBringsNobodyTheCampaignClosesItselfWithNoRecipients() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        moveClockTo(NOW.plusSeconds(4));

        deliver(page(launchOf(campaign), 0, 1, List.of()));

        assertThat(store.find(campaign.id())).contains(campaign.close(CloseReason.NO_RECIPIENTS, NOW.plusSeconds(4)));
        assertThat(all("invitations")).isEmpty();
        assertThat(outbox("campaigns.campaign.closed")).singleElement().satisfies(closed -> {
            assertThat(closed.path("campaignId").asString()).isEqualTo(campaign.id().toString());
            assertThat(closed.path("closeReason").asString()).isEqualTo("NO_RECIPIENTS");
            assertThat(closed.path("closedAt").asString()).isEqualTo("2090-03-04T15:00:04Z");
        });
        assertThat(outboxDocuments("campaigns.campaign.closed").get(0).get("aggregateVersion"))
                .satisfies(version -> assertThat(((Number) version).longValue()).isEqualTo(4));
    }

    @Test
    void whenEveryDonorWasInvitedLatelyTheCampaignClosesItselfAfterItsLastPage() {
        Campaign first = active(BloodType.O_NEG, POINT);
        List<UUID> donors = donors(2);
        deliver(page(launchOf(first), 0, 1, donors));
        Campaign second = active(BloodType.O_NEG, null);

        deliver(page(launchOf(second), 1, 2, donors.subList(1, 2)));
        assertThat(store.find(second.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
        deliver(page(launchOf(second), 0, 2, donors.subList(0, 1)));

        Campaign closed = store.find(second.id()).orElseThrow();
        assertThat(closed.status()).isEqualTo(CampaignStatus.CLOSED);
        assertThat(closed.closeReason()).isEqualTo(CloseReason.NO_RECIPIENTS);
        assertThat(invitationsOf(second)).isEmpty();
        // The one that did invite stays open.
        assertThat(store.find(first.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
        assertThat(invitationsOf(first)).hasSize(2);
    }

    // --- pages nobody waits for ------------------------------------------------------------------------------------

    @Test
    void aPageForACampaignThatIsNoLongerActiveInvitesNobody() {
        Campaign cancelled = active(BloodType.O_NEG, POINT);
        store.update(cancelled.cancel(NOW.plusSeconds(1)));
        Campaign invited = active(BloodType.A_NEG, POINT);
        while (rabbit.receive("campaigns.commands.dlq", 100) != null) {
            // left by an earlier test
        }

        deliver(page(launchOf(invited), 0, 1, donors(1)));
        deliver(page(launchOf(cancelled), 0, 1, donors(3)));
        deliver(page(UUID.randomUUID(), 0, 1, donors(3)));

        assertThat(all("invitations")).hasSize(1);
        assertThat(all("contacts")).hasSize(1);
        assertThat(all("launch_pages")).hasSize(1);
        assertThat(outboxDocuments("notifications.send-invitation")).hasSize(1);
        // Nothing is wrong with those messages: they are acknowledged, not dead-lettered.
        assertThat(rabbit.receive("campaigns.commands.dlq", 500)).isNull();
    }

    @Test
    void aPageThatBreaksItsContractIsDeadLetteredAtOnce() {
        Campaign campaign = active(BloodType.O_NEG, POINT);
        UUID launch = launchOf(campaign);
        Envelope tooManyDonors = page(launch, 0, 1, donors(201));
        Envelope pastTheLastPage = page(launch, 1, 1, donors(1));
        Envelope withoutDonors = page(launch, 0, 1, donors(1));
        ((ObjectNode) withoutDonors.payload()).remove("donorIds");
        Envelope withSomethingThatIsNotAnId = page(launch, 0, 1, donors(1));
        ((ArrayNode) withSomethingThatIsNotAnId.payload().get("donorIds")).add("someone");
        Envelope withABloodType = page(launch, 0, 1, donors(1));
        ((ObjectNode) withABloodType.payload()).put("bloodType", "O_NEG");
        while (rabbit.receive("campaigns.commands.dlq", 100) != null) {
            // left by an earlier test
        }

        List<Envelope> broken = List.of(tooManyDonors, pastTheLastPage, withoutDonors, withSomethingThatIsNotAnId,
                withABloodType);
        broken.forEach(this::deliver);

        List<UUID> dead = new ArrayList<>();
        for (Message message = rabbit.receive("campaigns.commands.dlq", 2000); message != null;
                message = rabbit.receive("campaigns.commands.dlq", 500)) {
            dead.add(codec.read(message.getBody()).eventId());
        }
        assertThat(dead).containsExactlyInAnyOrderElementsOf(broken.stream().map(Envelope::eventId).toList());
        assertThat(all("invitations")).isEmpty();
        assertThat(all("contacts")).isEmpty();
        assertThat(store.find(campaign.id())).contains(campaign);
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    /** Version 3: launched now for 14 days, waiting for the pages of its launch. */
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

    /** The id of the question "who can this campaign invite". */
    private static UUID launchOf(Campaign active) {
        return active.audience().requestId();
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

    /** HMAC-SHA256 of the id with the secret of the tests, computed here and not by the service. */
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

    /** One page of the answer of ms-donors, as its contract writes it: a conversation of its own, no cause. */
    private Envelope page(UUID launchId, int page, int pages, List<UUID> donorIds) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", launchId.toString());
        payload.put("mode", "LAUNCH");
        payload.put("total", Math.max(donorIds.size(), pages > 1 ? pages : 0));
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
