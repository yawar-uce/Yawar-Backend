package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.Exchanges;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The invitations of the campaigns: from the command of ms-campaigns to the phone or the mailbox, and the answer that
 * tells how each one ended. The sender runs when the test says, as in {@link SendingIT}.
 */
class InvitationsIT extends ApiIT {

    private static final String COMMAND = "notifications.send-invitation";
    private static final String OUTCOME = "campaigns.invitation-outcome";
    private static final String SUBJECT = "Tu donación puede ayudar esta semana";
    private static final String BODY = "Hola. En este momento necesitamos más donantes de sangre. Si puedes donar, "
            + "reserva tu cita en el punto de donación que prefieras. Gracias por ser parte de Yawar.";
    private static final String BOOK = "http://localhost:5173/donor/points";

    @Autowired ContactStore contacts;
    @Autowired Sender sender;
    @Autowired TransactionTemplate tx;
    @Autowired StringRedisTemplate redis;

    private final String chat = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L));

    /** A command as ms-campaigns sends it. */
    private record Command(UUID invitation, Envelope envelope) {
    }

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
        for (Channel channel : List.of(Channel.EMAIL, Channel.TELEGRAM)) {
            redis.delete("notifications:pause:" + channel);
        }
    }

    @Test
    void anInvitationIsInTheInboxAndInTheMailboxWithTheLinkToBook() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);

        assertThat(jdbc.sql("SELECT kind, title, body, link FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor.id()).query().listOfRows()).singleElement().satisfies(n -> assertThat(n)
                        .containsEntry("kind", "CAMPAIGN_INVITATION").containsEntry("title", SUBJECT)
                        .containsEntry("body", BODY).containsEntry("link", "/donor/points"));
        assertThat(outcomes(command)).as("nothing is known before it goes out").isEmpty();

        sender.run();

        JsonNode mail = onlyMail(donor);
        assertThat(mail.path("Subject").asString()).isEqualTo(SUBJECT);
        assertThat(mail.path("Text").asString().replace("\r", "")).startsWith(BODY + "\n\n" + BOOK);
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "SENT").containsEntry("kind",
                "CAMPAIGN_INVITATION");
        assertThat(outcomes(command)).containsExactly("SENT");
    }

    @Test
    void whoLinkedTelegramGetsItThere() throws Exception {
        Donor donor = withTelegram(true);
        Command command = invite(donor);
        sender.run();

        assertThat(TELEGRAM.sentTo(chat)).singleElement()
                .satisfies(m -> assertThat(m.text()).startsWith(SUBJECT + "\n\n" + BODY + "\n\n" + BOOK));
        assertThat(mails(donor)).isEmpty();
        assertThat(outcomes(command)).containsExactly("SENT");
    }

    /** The answer goes to ms-campaigns alone, as the contract of ms-campaigns says, and never names the donor. */
    @Test
    void theOutcomeNamesTheInvitationAndNothingElse() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);
        sender.run();
        assertThat(outcomes(command)).containsExactly("SENT");

        Map<String, Object> row = jdbc.sql("SELECT exchange, routing_key, aggregate_type, payload::text AS payload, "
                        + "trace_context::text AS trace FROM outbox WHERE event_type = ? AND aggregate_id = ?")
                .param(OUTCOME).param(command.invitation().toString()).query().singleRow();
        assertThat(row).containsEntry("exchange", Exchanges.COMMANDS).containsEntry("routing_key", OUTCOME)
                .containsEntry("aggregate_type", "invitation");
        JsonNode payload = codec.mapper().readTree((String) row.get("payload"));
        assertThat(payload.propertyNames()).containsExactlyInAnyOrder("invitationId", "outcome");
        assertThat(payload.path("invitationId").asString()).isEqualTo(command.invitation().toString());
        JsonNode contract = YAMLMapper.builder().build().readTree(
                Files.readString(Path.of("..", "docs", "asyncapi", "ms-campaigns.yaml")));
        ObjectNode schema = ((ObjectNode) contract.at("/components/schemas/InvitationOutcome")).deepCopy();
        assertThat(schema.path("additionalProperties").asBoolean(true)).isFalse();
        assertThat(SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_7).getSchema(schema)
                .validate(payload)).isEmpty();

        JsonNode trace = codec.mapper().readTree((String) row.get("trace"));
        assertThat(trace.path("correlationId").asString()).as("the conversation of the invitation")
                .isEqualTo(command.envelope().correlationId());
        assertThat(trace.path("causationId").asString()).isEqualTo(command.envelope().eventId().toString());
        assertThat(row.toString()).doesNotContain(donor.id().toString(), donor.email(), donor.user());
    }

    /** The events of the results would tell every service who was invited, and when. */
    @Test
    void anInvitationPublishesNoEventOfItsDelivery() throws Exception {
        Donor sent = withEmail();
        invite(sent);
        Donor failed = withTelegram(false);
        invite(failed);
        TELEGRAM.answerTo(chat, 403, "{}");
        sender.run();

        assertThat(delivery(sent, "EMAIL")).containsEntry("status", "SENT");
        assertThat(delivery(failed, "TELEGRAM")).containsEntry("status", "FAILED");
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE exchange = ? AND (payload::text LIKE ? "
                        + "OR payload::text LIKE ? OR payload::text LIKE '%CAMPAIGN_INVITATION%')")
                .param(Exchanges.EVENTS).param("%" + sent.id() + "%").param("%" + failed.id() + "%")
                .query(Long.class).single()).isZero();
    }

    @Test
    void withoutTheConsentNothingIsWrittenAndTheAnswerSaysSo() throws Exception {
        Donor never = donor();
        Donor withdrew = donor();
        donors.change(withdrew.id(), r -> r.withCommunications(true, 1));
        donors.change(withdrew.id(), r -> r.withCommunications(false, 2));
        Donor nobodyKnows = unknownDonor();
        Donor deleted = withEmail();
        donors.change(deleted.id(), r -> r.erase());

        for (Donor donor : List.of(never, withdrew, nobodyKnows, deleted)) {
            Command command = command(donor.id());
            handled(command);

            assertThat(outcomes(command)).containsExactly("SKIPPED_CONSENT");
            assertThat(messages(donor)).isZero();
            assertThat(deliveries(donor)).isEmpty();
        }
    }

    @Test
    void withoutAnAddressItStaysInTheInboxAndTheAnswerIsFailed() throws Exception {
        Donor donor = consenting();
        Command command = invite(donor);

        assertThat(messages(donor)).isEqualTo(1);
        assertThat(deliveries(donor)).isEmpty();
        assertThat(outcomes(command)).containsExactly("FAILED");
    }

    /** The consent is looked at again right before it goes out. */
    @Test
    void theConsentWithdrawnBeforeItGoesOutStopsIt() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);
        donors.change(donor.id(), r -> r.withCommunications(false, 9));

        sender.run();

        assertThat(mails(donor)).isEmpty();
        assertThat(delivery(donor, "EMAIL")).containsEntry("status", "CANCELLED");
        assertThat(outcomes(command)).containsExactly("SKIPPED_CONSENT");
    }

    /** What Telegram gives up goes out by email, and only the email decides the answer. */
    @Test
    void telegramThatGoesOnFailingFallsToEmailAndThenItIsSent() throws Exception {
        CLOCK.stopAt(Instant.now().truncatedTo(ChronoUnit.SECONDS));
        Donor donor = withTelegram(true);
        Command command = invite(donor);
        TELEGRAM.answerTo(chat, 500, "{}");

        for (int i = 0; i < 2; i++) {
            sender.run();
            assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "PENDING").containsEntry("attempts", i + 1);
            assertThat(mails(donor)).isEmpty();
            assertThat(outcomes(command)).as("after try %d", i + 1).isEmpty();
            CLOCK.advance(Duration.ofHours(1));
        }
        // The third try is the last one of Telegram, and what it gives up goes out by email in the same run.
        sender.run();

        assertThat(delivery(donor, "TELEGRAM")).containsEntry("status", "FAILED").containsEntry("attempts", 3);
        onlyMail(donor);
        assertThat(outcomes(command)).containsExactly("SENT");
    }

    @Test
    void whenEveryTryFailsTheAnswerIsFailed() throws Exception {
        Donor donor = withTelegram(false);
        Command command = invite(donor);
        TELEGRAM.answerTo(chat, 500, "{}");
        for (int i = 0; i < 6; i++) {
            sender.run();
            CLOCK.advance(Duration.ofHours(3));
        }

        assertThat(deliveries(donor)).singleElement()
                .satisfies(d -> assertThat(d).containsEntry("status", "FAILED").containsEntry("attempts", 3));
        assertThat(outcomes(command)).containsExactly("FAILED");
    }

    /** By the id of the message, and by the id of the invitation when the command is written again. */
    @Test
    void theSameInvitationIsHandledOnce() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);
        send(command.envelope());
        Command again = new Command(command.invitation(), envelope(command.invitation(), donor.id(), SUBJECT, BODY));
        handled(again);
        sender.run();
        sender.run();

        assertThat(messages(donor)).isEqualTo(1);
        onlyMail(donor);
        assertThat(outcomes(command)).containsExactly("SENT");
    }

    @Test
    void aCommandThatCannotBeReadGoesToTheDeadLetters() throws Exception {
        Donor donor = withEmail();
        UUID invitation = UUID.randomUUID();
        List<String> wrong = List.of(
                "{\"invitationId\":\"%s\",\"subject\":\"s\",\"body\":\"b\"}".formatted(invitation),
                "{\"invitationId\":\"%s\",\"donorId\":\"%s\",\"subject\":\"%s\",\"body\":\"b\"}".formatted(invitation,
                        donor.id(), "s".repeat(121)),
                "{\"invitationId\":\"%s\",\"donorId\":\"%s\",\"subject\":\"s\",\"body\":\"%s\"}".formatted(invitation,
                        donor.id(), "b".repeat(1001)));
        for (String payload : wrong) {
            send(envelope(invitation, payload));
        }

        for (int i = 0; i < wrong.size(); i++) {
            Message dead = rabbit.receive("notifications.commands.dlq", PATIENCE.toMillis());
            assertThat(dead).as("dead letter %d", i + 1).isNotNull();
        }
        assertThat(messages(donor)).isZero();
    }

    @Test
    void theAccountDeletedBeforeItGoesOutEndsTheInvitation() throws Exception {
        Donor donor = withEmail();
        Command command = invite(donor);
        UUID delivery = (UUID) delivery(donor, "EMAIL").get("id");

        donors.change(donor.id(), r -> r.erase());
        sender.run();

        assertThat(mails(donor)).isEmpty();
        assertThat(jdbc.sql("SELECT status FROM delivery WHERE id = ?").param(delivery).query(String.class).single())
                .isEqualTo("CANCELLED");
        assertThat(outcomes(command)).containsExactly("SKIPPED_CONSENT");
    }

    /** A campaign asks for one blood type: who was invited, and when, would say the type of a donor. */
    @Test
    void theDeliveryLogDoesNotSayWhoWasInvited() throws Exception {
        Donor donor = withEmail();
        invite(donor);
        UUID delivery = (UUID) delivery(donor, "EMAIL").get("id");

        JsonNode ofTheDonor = json(200, get(BASE + "/deliveries").param("donorId", donor.id().toString()),
                as("auditor"));
        assertThat(ofTheDonor.path("totalItems").asLong()).isZero();
        JsonNode all = json(200, get(BASE + "/deliveries").param("size", "50"), as("administrator"));
        JsonNode row = all.path("items").valueStream().filter(d -> delivery.toString().equals(d.path("id").asString()))
                .findFirst().orElseThrow();
        assertThat(row.path("kind").asString()).isEqualTo("CAMPAIGN_INVITATION");
        assertThat(row.path("donorId").isNull()).isTrue();
    }

    private Donor consenting() {
        Donor donor = donor();
        donors.change(donor.id(), r -> r.withCommunications(true, 1));
        return donor;
    }

    private Donor withEmail() {
        Donor donor = consenting();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).withEmail(donor.email())));
        return donor;
    }

    private Donor withTelegram(boolean email) {
        Donor donor = email ? withEmail() : consenting();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).link(chat, Instant.now())));
        return donor;
    }

    /** The command arrived and was handled. */
    private Command invite(Donor donor) {
        Command command = command(donor.id());
        handled(command);
        return command;
    }

    private Command command(UUID donor) {
        UUID invitation = UUID.randomUUID();
        return new Command(invitation, envelope(invitation, donor, SUBJECT, BODY));
    }

    private void handled(Command command) {
        send(command.envelope());
        waitForTheInbox(command.envelope().eventId());
    }

    private Envelope envelope(UUID invitation, UUID donor, String subject, String body) {
        return envelope(invitation, codec.mapper().createObjectNode().put("invitationId", invitation.toString())
                .put("donorId", donor.toString()).put("subject", subject).put("body", body).toString());
    }

    private Envelope envelope(UUID invitation, String payload) {
        return new Envelope(UUID.randomUUID(), COMMAND, invitation.toString(), 1, CLOCK.instant(), 1,
                UUID.randomUUID().toString(), null, null, "ms-campaigns", codec.mapper().readTree(payload));
    }

    @Override
    protected void send(Envelope envelope) {
        rabbit.send(Exchanges.COMMANDS, envelope.eventType(), MessageBuilder.withBody(codec.write(envelope))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
    }

    /** What ms-campaigns was told about the invitation, the oldest first. */
    private List<String> outcomes(Command command) {
        return jdbc.sql("SELECT payload ->> 'outcome' FROM outbox WHERE event_type = ? AND aggregate_id = ? "
                        + "ORDER BY created_at").param(OUTCOME).param(command.invitation().toString())
                .query(String.class).list();
    }

    private long messages(Donor donor) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor.id()).query(Long.class).single();
    }

    private List<Map<String, Object>> deliveries(Donor donor) {
        return jdbc.sql("SELECT * FROM delivery WHERE donor_id = ?").param(donor.id()).query().listOfRows();
    }

    private Map<String, Object> delivery(Donor donor, String channel) {
        List<Map<String, Object>> all = deliveries(donor).stream().filter(d -> channel.equals(d.get("channel"))).toList();
        assertThat(all).as("deliveries by %s", channel).hasSize(1);
        return all.getFirst();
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
