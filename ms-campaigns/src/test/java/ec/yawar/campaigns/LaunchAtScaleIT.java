package ec.yawar.campaigns;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import ec.yawar.campaigns.application.port.CampaignStore;
import ec.yawar.campaigns.domain.BloodType;
import ec.yawar.campaigns.domain.Campaign;
import ec.yawar.campaigns.domain.Campaign.Definition;
import ec.yawar.campaigns.domain.CampaignOrigin;
import ec.yawar.campaigns.domain.CampaignStatus;
import ec.yawar.campaigns.domain.CampaignTemplate;
import ec.yawar.campaigns.domain.CampaignTemplates;
import ec.yawar.campaigns.infrastructure.scheduling.InvitationCommandPurgeJob;
import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;
import org.bson.Document;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.mock.web.MockHttpServletResponse;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * A launch for 5,000 donors from end to end (YAW-409), against the real MongoDB and RabbitMQ and with the relay of the
 * outbox running: the request answers before any donor is known, the 25 pages of ms-donors arrive through the broker
 * (out of order, some of them twice), every donor gets one invitation that really leaves, and after the purge no
 * document of the database holds the id of a donor. ms-donors and ms-notifications are played by the test.
 */
class LaunchAtScaleIT extends AbstractCampaignsIT {

    private static final CampaignTemplate TEMPLATE = CampaignTemplates.find("URGENT_NEED").orElseThrow();
    private static final UUID POINT = UUID.fromString("9a8b7c6d-5e4f-4a3b-8c2d-1e0f9a8b7c6d");
    private static final String SEND_INVITATION = "notifications.send-invitation";
    /** Where ms-notifications would read the invitations. */
    private static final String THEIR_QUEUE = "it.invitations-that-left";
    private static final int DONORS = 5000;
    private static final int PAGE = 200;
    private static final Pattern UUID_TEXT =
            Pattern.compile("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}");

    @Autowired CampaignStore store;
    @Autowired InvitationCommandPurgeJob purge;

    @BeforeEach
    void aQueueForTheInvitations() {
        rabbit.execute(channel -> {
            channel.queueDeclare(THEIR_QUEUE, false, false, false, null);
            channel.queueBind(THEIR_QUEUE, "yawar.commands", SEND_INVITATION);
            channel.queuePurge(THEIR_QUEUE);
            return null;
        });
    }

    @AfterEach
    void withoutThatQueue() {
        rabbit.execute(channel -> channel.queueDelete(THEIR_QUEUE));
    }

    @Test
    void aLaunchFor5000DonorsAnswersAtOnce_invitesEachOneOnce_andKeepsNoIdAfterThePurge() throws Exception {
        Campaign ready = ready(BloodType.O_NEG, POINT, DONORS);

        MockHttpServletResponse response = mvc.perform(post("/api/v1/campaigns/" + ready.id() + "/launch")
                .with(role("recruitment")).header("If-Match", "\"2\"")).andReturn().getResponse();

        // The request does not wait for anybody: the campaign is active and the donors were only asked for.
        assertThat(response.getStatus()).isEqualTo(202);
        Campaign active = store.find(ready.id()).orElseThrow();
        assertThat(active.status()).isEqualTo(CampaignStatus.ACTIVE);
        UUID launch = active.audience().requestId();
        assertThat(outbox("donors.resolve-audience")).last().satisfies(question -> {
            assertThat(question.path("mode").asString()).isEqualTo("LAUNCH");
            assertThat(question.path("audienceId").asString()).isEqualTo(launch.toString());
        });
        assertThat(count("invitations")).isZero();

        // ms-donors answers: 25 pages in any order, three of them answered again and one delivered twice.
        List<UUID> donors = Stream.generate(UUID::randomUUID).limit(DONORS).toList();
        List<Envelope> pages = new ArrayList<>();
        for (int page = 0; page < DONORS / PAGE; page++) {
            pages.add(page(launch, page, donors.subList(page * PAGE, (page + 1) * PAGE)));
        }
        for (int again : List.of(0, 12, 24)) {
            pages.add(page(launch, again, donors.subList(again * PAGE, (again + 1) * PAGE)));
        }
        Collections.shuffle(pages, new Random(409));
        int answers = pages.size();
        pages.add(1, pages.get(0));
        pages.forEach(page -> rabbit.send("yawar.commands", "campaigns.audience-resolved", message(page)));

        await("every answer was handled", () -> count("inbox") >= answers && count("invitations") >= DONORS);
        assertThat(count("launch_pages")).isEqualTo(DONORS / PAGE);
        assertThat(count("invitations")).isEqualTo(DONORS);
        assertThat(count("contacts")).isEqualTo(DONORS);
        assertThat(outboxDocuments(SEND_INVITATION)).hasSize(DONORS);

        // Every invitation leaves, each to one donor, and all of them are those donors.
        Set<String> invited = new HashSet<>();
        long quietSince = System.nanoTime();
        long deadline = System.nanoTime() + PATIENCE.toNanos() * 3;
        while (invited.size() < DONORS && System.nanoTime() < deadline) {
            Message message = rabbit.receive(THEIR_QUEUE, 500);
            if (message != null) {
                JsonNode payload = codec.read(message.getBody()).payload();
                assertThat(payload.propertyNames()).containsExactlyInAnyOrder("invitationId", "donorId", "subject", "body");
                invited.add(payload.path("donorId").asString());
                quietSince = System.nanoTime();
            } else if (System.nanoTime() - quietSince > Duration.ofSeconds(5).toNanos()) {
                // A publication the broker did not confirm in time is tried again later: let that time pass.
                moveClockTo(clock.instant().plusSeconds(61));
                quietSince = System.nanoTime();
            }
        }
        assertThat(invited).containsExactlyInAnyOrderElementsOf(donors.stream().map(UUID::toString).toList());
        await("every command is marked as published", () -> mongo.getCollection("outbox")
                .countDocuments(new Document("eventType", SEND_INVITATION).append("pending", true)) == 0);

        // Long after they left, the purge runs: the commands go, and with them the last ids.
        assertThat(uuidsInTheWholeDatabase()).containsAll(invited);
        assertThat(purge.purge(clock.instant().plus(Duration.ofDays(400)))).isEqualTo(DONORS);

        assertThat(uuidsInTheWholeDatabase()).doesNotContainAnyElementsOf(invited);
        assertThat(count("invitations")).isEqualTo(DONORS);
        assertThat(store.find(ready.id()).orElseThrow().status()).isEqualTo(CampaignStatus.ACTIVE);
    }

    // --- helpers ---------------------------------------------------------------------------------------------------

    private static void await(String what, BooleanSupplier condition) {
        long deadline = System.nanoTime() + PATIENCE.toNanos() * 3;
        while (!condition.getAsBoolean() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(200);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            }
        }
        assertThat(condition.getAsBoolean()).as(what).isTrue();
    }

    private long count(String collection) {
        return mongo.getCollection(collection).countDocuments();
    }

    /** Every UUID written anywhere in any document of any collection, also inside the JSON texts of the outbox. */
    private Set<String> uuidsInTheWholeDatabase() {
        Set<String> found = new TreeSet<>();
        for (String collection : mongo.getCollectionNames()) {
            for (Document document : mongo.getCollection(collection).find()) {
                Matcher matcher = UUID_TEXT.matcher(document.toJson());
                while (matcher.find()) {
                    found.add(matcher.group().toLowerCase());
                }
            }
        }
        return found;
    }

    /** Version 2: counted, waiting for somebody to launch it. */
    private Campaign ready(BloodType type, UUID pointId, int total) {
        Instant now = clock.instant();
        Campaign draft = Campaign.draft(UUID.randomUUID(), CampaignOrigin.MANUAL, false,
                new Definition(type, pointId, TEMPLATE, 14), null, UUID.randomUUID(), now);
        store.insert(draft);
        Campaign ready = draft.counted(draft.audience().requestId(), total, now);
        store.update(ready);
        return ready;
    }

    private Envelope page(UUID launchId, int page, List<UUID> donorIds) {
        ObjectNode payload = JSON.createObjectNode();
        payload.put("audienceId", launchId.toString());
        payload.put("mode", "LAUNCH");
        payload.put("total", DONORS);
        payload.put("page", page);
        payload.put("pages", DONORS / PAGE);
        ArrayNode ids = payload.putArray("donorIds");
        donorIds.forEach(id -> ids.add(id.toString()));
        return new Envelope(UUID.randomUUID(), "campaigns.audience-resolved", launchId.toString(), page + 1,
                Instant.now(), 1, "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private Message message(Envelope envelope) {
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setMessageId(envelope.eventId().toString());
        return new Message(codec.write(envelope), properties);
    }
}
