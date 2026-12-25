package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;

import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import ec.yawar.platform.envelope.Exchanges;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.ObjectNode;
import tools.jackson.dataformat.yaml.YAMLMapper;

/**
 * The invitations of the campaigns: from the command of ms-campaigns to the phone or the mailbox, and the answer that
 * tells how each one ended. The sender runs when the test says, as in {@link SendingIT}.
 */
class InvitationsIT extends InvitationTests {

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
        // On a day of its own: the log has one page of 50 at most, and other tests leave thousands of deliveries.
        LocalDate day = LocalDate.of(2031, 1, 1).plusDays(ThreadLocalRandom.current().nextInt(3000));
        CLOCK.stopAt(day.atTime(17, 0).toInstant(ZoneOffset.UTC));
        Donor donor = withEmail();
        invite(donor);
        UUID delivery = (UUID) delivery(donor, "EMAIL").get("id");

        JsonNode ofTheDonor = json(200, get(BASE + "/deliveries").param("donorId", donor.id().toString()),
                as("auditor"));
        assertThat(ofTheDonor.path("totalItems").asLong()).isZero();
        JsonNode all = json(200, get(BASE + "/deliveries").param("from", day.toString()).param("to", day.toString())
                .param("size", "50"), as("administrator"));
        JsonNode row = all.path("items").valueStream().filter(d -> delivery.toString().equals(d.path("id").asString()))
                .findFirst().orElseThrow();
        assertThat(row.path("kind").asString()).isEqualTo("CAMPAIGN_INVITATION");
        assertThat(row.path("donorId").isNull()).isTrue();
    }
}
