package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.delivery.SendRate;
import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.application.message.Messages;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.notifications.domain.message.Message;
import ec.yawar.notifications.domain.message.Texts;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * From the message to the phone or the mailbox, against a Telegram of the tests and Mailpit. The scheduled run is off here
 * ({@code sending.interval} of an hour): each test says when the sender runs, and the clock says when it is time again.
 */
@ExtendWith(OutputCaptureExtension.class)
class SendingIT extends ApiIT {

    private static final Message THANKS = Texts.donationThanks(LocalDate.of(2027, 1, 8));

    @Autowired Messages messages;
    @Autowired ContactStore contacts;
    @Autowired Sender sender;
    @Autowired SendRate rate;
    @Autowired TransactionTemplate tx;
    @Autowired StringRedisTemplate redis;

    private final String chat = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L));

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
        for (Channel channel : List.of(Channel.EMAIL, Channel.TELEGRAM)) {
            redis.delete("notifications:pause:" + channel);
        }
    }

    @Test
    void theEmailHasTheTextAndTheLinkAtTheEnd() throws Exception {
        Donor donor = withEmail();
        tell(donor, THANKS);
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "PENDING").containsEntry("attempts", 0);

        sender.run();

        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "SENT").containsEntry("attempts", 1);
        JsonNode mail = onlyMail(donor);
        assertThat(mail.path("Subject").asString()).isEqualTo("Gracias por donar");
        assertThat(mail.path("Text").asString().strip().replace("\r", ""))
                .isEqualTo(THANKS.body() + "\n\nhttp://localhost:5173/donor/appointments");
        assertThat(mail.at("/From/Address").asString()).isEqualTo("no-reply@yawar.local");
    }

    @Test
    void whoLinkedTelegramGetsItThereAndNoEmail() throws Exception {
        Donor donor = withTelegram(true);
        tell(donor, THANKS);
        sender.run();

        assertThat(TELEGRAM.sentTo(chat)).singleElement().satisfies(m -> assertThat(m.text())
                .startsWith("Gracias por donar\n\n").endsWith("\n\nhttp://localhost:5173/donor/appointments"));
        assertThat(mails(donor)).isEmpty();
        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "SENT");
    }

    @Test
    void withoutAnAddressTheMessageIsOnlyInTheInbox() {
        Donor donor = donor();
        tell(donor, THANKS);

        assertThat(deliveries(donor)).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor.id()).query(Long.class).single()).isEqualTo(1);
    }

    /** The same cause, the same person and the same channel: once, also when the cause comes again. */
    @Test
    void theSameCauseIsSentOnce() throws Exception {
        Donor donor = withEmail();
        String source = UUID.randomUUID().toString();
        messages.toDonor(source, donor.id(), THANKS);
        messages.toDonor(source, donor.id(), THANKS);
        sender.run();
        sender.run();

        onlyMail(donor);
    }

    @Test
    void telegramThatGoesOnFailingFallsToEmail() throws Exception {
        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        CLOCK.stopAt(start);
        Donor donor = withTelegram(true);
        tell(donor, THANKS);
        TELEGRAM.answerTo(chat, 500, "{}");

        sender.run();
        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "PENDING").containsEntry("attempts", 1)
                .containsEntry("error_code", "UNAVAILABLE");
        assertThat(next(donor, "TELEGRAM")).isCloseTo(start.plusSeconds(30), within(6, ChronoUnit.SECONDS));
        sender.run();
        assertThat(delivery(donor, "TELEGRAM")).as("not before its time").containsEntry("attempts", 1);

        CLOCK.advance(Duration.ofMinutes(1));
        sender.run();
        assertThat(next(donor, "TELEGRAM")).as("each wait is longer").isAfter(start.plusSeconds(60 + 90));
        CLOCK.advance(Duration.ofMinutes(5));
        sender.run();
        sender.run();

        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "FAILED").containsEntry("attempts", 3);
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "SENT");
        onlyMail(donor);
    }

    @Test
    void withoutEmailTheLastTryIsTheEnd() {
        Donor donor = withTelegram(false);
        tell(donor, THANKS);
        TELEGRAM.answerTo(chat, 500, "{}");
        for (int i = 0; i < 6; i++) {
            sender.run();
            CLOCK.advance(Duration.ofHours(3));
        }

        assertThat(deliveries(donor)).singleElement()
                .satisfies(d -> assertThat(d).containsEntry("status", "FAILED").containsEntry("attempts", 3));
    }

    /** Telegram says how long to wait: that is not a failed try, and it is for the whole channel. */
    @Test
    void tooManyRequestsPauseTheChannelForWhatTelegramAsks() {
        Instant start = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        CLOCK.stopAt(start);
        Donor donor = withTelegram(true);
        tell(donor, THANKS);
        TELEGRAM.answerTo(chat, 429, "{\"parameters\":{\"retry_after\":120}}");

        sender.run();

        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "PENDING").containsEntry("attempts", 0);
        assertThat(next(donor, "TELEGRAM")).isEqualTo(start.plusSeconds(120));
        assertThat(rate.take(Channel.TELEGRAM)).as("nobody else sends meanwhile").isFalse();
        assertThat(rate.take(Channel.EMAIL)).isTrue();
    }

    @Test
    void whoBlocksTheBotIsUnlinkedAndGetsTheEmail() throws Exception {
        Donor donor = withTelegram(true);
        tell(donor, THANKS);
        TELEGRAM.answerTo(chat, 403, "{}");

        sender.run();
        sender.run();

        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "FAILED").containsEntry("error_code", "BLOCKED");
        onlyMail(donor);
        tx.executeWithoutResult(t -> {
            assertThat(contacts.find(donor.id()).chatId()).isNull();
            assertThat(contacts.find(donor.id()).channel()).isEqualTo(Channel.EMAIL);
        });
    }

    @Test
    void whoUnlinkedTelegramBeforeItWentOutGetsTheEmail() throws Exception {
        Donor donor = withTelegram(true);
        tell(donor, THANKS);
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).unlink()));

        sender.run();
        sender.run();

        assertThat(TELEGRAM.sentTo(chat)).isEmpty();
        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "FAILED").containsEntry("error_code", "NO_ADDRESS");
        onlyMail(donor);
    }

    @Test
    void theAccountDeletedBeforeItWentOutGetsNothing() throws Exception {
        Donor donor = withEmail();
        tell(donor, THANKS);
        UUID id = (UUID) delivery(donor, "EMAIL").get("id");
        donors.change(donor.id(), r -> r.erase());

        sender.run();

        assertThat(mails(donor)).isEmpty();
        assertThat(jdbc.sql("SELECT status, donor_id FROM delivery WHERE id = ?").param(id).query().singleRow())
                .containsEntry("status", "CANCELLED").containsEntry("donor_id", null);
    }

    /** The consent is checked when it is sent, and only for the messages that depend on it. */
    @Test
    void whoWithdrewTheConsentGetsOnlyTheMessagesOfTheirAppointments() throws Exception {
        Donor donor = withEmail();
        donors.change(donor.id(), r -> r.withCommunications(true, 5));
        tell(donor, Texts.canDonateAgain());
        donors.change(donor.id(), r -> r.withCommunications(false, 6));
        sender.run();
        assertThat(mails(donor)).isEmpty();
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "CANCELLED");

        tell(donor, THANKS);
        sender.run();
        onlyMail(donor);
    }

    @Test
    void fourReplicasSendEachMessageOnce() throws Exception {
        List<Donor> all = new ArrayList<>();
        for (int i = 0; i < 24; i++) {
            Donor donor = withEmail();
            all.add(donor);
            tell(donor, THANKS);
        }

        try (var replicas = Executors.newFixedThreadPool(4)) {
            List<Future<?>> runs = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                runs.add(replicas.submit(sender::run));
            }
            for (Future<?> run : runs) {
                run.get();
            }
        }
        // The rate of the test is high, but a run stops when it is reached: another one goes on.
        sender.run();

        for (Donor donor : all) {
            onlyMail(donor);
        }
    }

    /** A replica that died in the middle keeps the message for a while only: at least once. */
    @Test
    void whatADeadReplicaTookIsSentLater() throws Exception {
        Donor donor = withEmail();
        tell(donor, THANKS);
        assertThat(jdbc.sql("UPDATE delivery SET next_attempt_at = ? WHERE donor_id = ?")
                .param(OffsetDateTime.now().plusMinutes(1)).param(donor.id()).update()).isEqualTo(1);
        sender.run();
        assertThat(mails(donor)).isEmpty();

        CLOCK.advance(Duration.ofMinutes(2));
        sender.run();
        onlyMail(donor);
    }

    @Test
    void theResultIsPublishedWithIdsOnly(CapturedOutput output) throws Exception {
        Donor ok = withEmail();
        tell(ok, THANKS);
        Donor blocked = withTelegram(false);
        tell(blocked, THANKS);
        TELEGRAM.answerTo(chat, 403, "{}");
        sender.run();

        JsonNode contract = YAMLMapper.builder().build().readTree(
                Files.readString(Path.of("..", "docs", "asyncapi", "ms-notifications.yaml")));
        for (var expected : Map.of("notifications.notification.sent", ok, "notifications.notification.failed", blocked)
                .entrySet()) {
            JsonNode payload = published(expected.getKey(), expected.getValue());
            String name = expected.getKey().endsWith("sent") ? "NotificationSent" : "NotificationFailed";
            ObjectNode schema = ((ObjectNode) contract.at("/components/schemas/" + name)).deepCopy();
            assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
            schema.set("components", contract.path("components"));
            assertThat(SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(schema)
                    .validate(payload)).isEmpty();
            assertThat(payload.path("template").asString()).isEqualTo("DONATION_THANKS");
            assertThat(payload.toString()).doesNotContain(expected.getValue().email(), chat, "Gracias");
        }
        assertThat(output.getAll()).doesNotContain(ok.email(), chat);
    }

    @Test
    void anEventOfAnAppointmentReachesTheMailbox() throws Exception {
        Donor donor = withEmail();
        CLOCK.stopAt(Instant.parse("2027-01-01T12:00:00Z"));   // a message about a visit expires when it begins
        waitForTheInbox(publish("appointments.appointment.booked", UUID.randomUUID().toString(), 0, """
                {"appointmentId":"%s","donorId":"%s","slotId":"%s","pointId":"%s","date":"2027-01-08",
                 "startsAt":"2027-01-08T14:30:00Z","pointName":"Centro Norte","pointAddress":"Av. Prensa 1"}"""
                .formatted(UUID.randomUUID(), donor.id(), UUID.randomUUID(), UUID.randomUUID())).eventId());
        sender.run();

        assertThat(onlyMail(donor).path("Text").asString()).contains("a las 09:30 en Centro Norte, Av. Prensa 1");
    }

    private Donor withEmail() {
        Donor donor = donor();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).withEmail(donor.email())));
        return donor;
    }

    private Donor withTelegram(boolean email) {
        Donor donor = email ? withEmail() : donor();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).link(chat, Instant.now())));
        return donor;
    }

    private void tell(Donor donor, Message message) {
        messages.toDonor(UUID.randomUUID().toString(), donor.id(), message);
    }

    private List<Map<String, Object>> deliveries(Donor donor) {
        return jdbc.sql("SELECT * FROM delivery WHERE donor_id = ?").param(donor.id()).query().listOfRows();
    }

    private Map<String, Object> delivery(Donor donor, String channel) {
        List<Map<String, Object>> all = deliveries(donor).stream().filter(d -> channel.equals(d.get("channel"))).toList();
        assertThat(all).hasSizeGreaterThanOrEqualTo(1);
        return all.getFirst();
    }

    private Instant next(Donor donor, String channel) {
        return jdbc.sql("SELECT next_attempt_at FROM delivery WHERE donor_id = ? AND channel = ?").param(donor.id())
                .param(channel).query(OffsetDateTime.class).single().toInstant();
    }

    private JsonNode published(String type, Donor donor) {
        String payload = await().atMost(PATIENCE).until(() -> jdbc.sql(
                "SELECT payload::text FROM outbox WHERE event_type = ? AND payload::text LIKE ?").param(type)
                .param("%" + donor.id() + "%").query(String.class).list(), l -> l.size() == 1).getFirst();
        JsonNode json = codec.mapper().readTree(payload);
        return json.has("payload") ? json.path("payload") : json;
    }

    private JsonNode onlyMail(Donor donor) throws Exception {
        List<String> all = mails(donor);
        assertThat(all).hasSize(1);
        return mailpit("message/" + all.getFirst());
    }

    private List<String> mails(Donor donor) throws Exception {
        return mailpit("search?query=to:" + donor.email()).path("messages").valueStream()
                .map(m -> m.path("ID").asString()).toList();
    }

    private JsonNode mailpit(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://"
                + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/" + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        return codec.mapper().readTree(response.body());
    }
}
