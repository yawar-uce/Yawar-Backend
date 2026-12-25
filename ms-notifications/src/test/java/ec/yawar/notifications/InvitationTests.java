package ec.yawar.notifications;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.notifications.application.contact.ContactStore;
import ec.yawar.notifications.application.delivery.Sender;
import ec.yawar.notifications.domain.contact.Channel;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.Exchanges;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.AfterEach;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;

/**
 * What the tests of the invitations of the campaigns share: the command as ms-campaigns sends it, donors that can be
 * invited, and what came out. The sender runs when the test says, as in {@link SendingIT}.
 */
abstract class InvitationTests extends ApiIT {

    static final String COMMAND = "notifications.send-invitation";
    static final String OUTCOME = "campaigns.invitation-outcome";
    static final String SUBJECT = "Tu donación puede ayudar esta semana";
    static final String BODY = "Hola. En este momento necesitamos más donantes de sangre. Si puedes donar, "
            + "reserva tu cita en el punto de donación que prefieras. Gracias por ser parte de Yawar.";
    static final String BOOK = "http://localhost:5173/donor/points";

    @Autowired ContactStore contacts;
    @Autowired Sender sender;
    @Autowired TransactionTemplate tx;
    @Autowired StringRedisTemplate redis;

    final String chat = Long.toString(ThreadLocalRandom.current().nextLong(1_000_000_000L, 9_000_000_000L));

    /** A command as ms-campaigns sends it. */
    record Command(UUID invitation, Envelope envelope) {
    }

    @AfterEach
    void nothingIsLeftForTheNextTest() {
        jdbc.sql("UPDATE delivery SET status = 'CANCELLED', next_attempt_at = NULL WHERE status = 'PENDING'").update();
        for (Channel channel : List.of(Channel.EMAIL, Channel.TELEGRAM)) {
            redis.delete("notifications:pause:" + channel);
        }
    }

    /** A donor with the consent COMMUNICATIONS and no address. */
    Donor consenting() {
        Donor donor = donor();
        donors.change(donor.id(), r -> r.withCommunications(true, 1));
        return donor;
    }

    Donor withEmail() {
        Donor donor = consenting();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).withEmail(donor.email())));
        return donor;
    }

    Donor withTelegram(boolean email) {
        Donor donor = email ? withEmail() : consenting();
        tx.executeWithoutResult(t -> contacts.save(contacts.find(donor.id()).link(chat, Instant.now())));
        return donor;
    }

    /** The command arrived and was handled. */
    Command invite(Donor donor) {
        Command command = command(donor.id());
        handled(command);
        return command;
    }

    Command command(UUID donor) {
        UUID invitation = UUID.randomUUID();
        return new Command(invitation, envelope(invitation, donor, SUBJECT, BODY));
    }

    void handled(Command command) {
        send(command.envelope());
        waitForTheInbox(command.envelope().eventId());
    }

    Envelope envelope(UUID invitation, UUID donor, String subject, String body) {
        return envelope(invitation, codec.mapper().createObjectNode().put("invitationId", invitation.toString())
                .put("donorId", donor.toString()).put("subject", subject).put("body", body).toString());
    }

    Envelope envelope(UUID invitation, String payload) {
        return new Envelope(UUID.randomUUID(), COMMAND, invitation.toString(), 1, CLOCK.instant(), 1,
                UUID.randomUUID().toString(), null, null, "ms-campaigns", codec.mapper().readTree(payload));
    }

    @Override
    protected void send(Envelope envelope) {
        rabbit.send(Exchanges.COMMANDS, envelope.eventType(), MessageBuilder.withBody(codec.write(envelope))
                .setContentType(MessageProperties.CONTENT_TYPE_JSON).build());
    }

    /** What ms-campaigns was told about the invitation, the oldest first. */
    List<String> outcomes(Command command) {
        return jdbc.sql("SELECT payload ->> 'outcome' FROM outbox WHERE event_type = ? AND aggregate_id = ? "
                        + "ORDER BY created_at").param(OUTCOME).param(command.invitation().toString())
                .query(String.class).list();
    }

    /** The messages in the inbox of the donor. */
    long messages(Donor donor) {
        return jdbc.sql("SELECT count(*) FROM notification WHERE audiences @> ARRAY[?]::text[]")
                .param("donor:" + donor.id()).query(Long.class).single();
    }

    List<Map<String, Object>> deliveries(Donor donor) {
        return jdbc.sql("SELECT * FROM delivery WHERE donor_id = ?").param(donor.id()).query().listOfRows();
    }

    Map<String, Object> delivery(Donor donor, String channel) {
        List<Map<String, Object>> all = deliveries(donor).stream().filter(d -> channel.equals(d.get("channel"))).toList();
        assertThat(all).as("deliveries by %s", channel).hasSize(1);
        return all.getFirst();
    }

    JsonNode onlyMail(Donor donor) throws Exception {
        List<String> all = mails(donor);
        assertThat(all).hasSize(1);
        return mailpit("message/" + all.getFirst());
    }

    List<String> mails(Donor donor) throws Exception {
        return mailpit("search?query=to:" + donor.email()).path("messages").valueStream()
                .map(m -> m.path("ID").asString()).toList();
    }

    JsonNode mailpit(String path) throws Exception {
        HttpResponse<String> response = HttpClient.newHttpClient().send(HttpRequest.newBuilder(URI.create("http://"
                + MAILPIT.getHost() + ":" + MAILPIT.getMappedPort(8025) + "/api/v1/" + path)).build(),
                HttpResponse.BodyHandlers.ofString());
        return codec.mapper().readTree(response.body());
    }
}
