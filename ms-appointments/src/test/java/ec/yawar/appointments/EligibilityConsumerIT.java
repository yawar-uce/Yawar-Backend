package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.BaseConsumer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/**
 * The eligibility projection is fed by {@code donors.eligibility.changed} through a real RabbitMQ (queue
 * {@code appointments.eligibility}, idempotent inbox, retry and dead-letter queues): a donor who was told
 * "donor-not-ready" can book once the event has arrived, and redelivery, reordering, a moving subject and poison
 * messages are harmless.
 *
 * <p>Delivery is awaited with Awaitility, never with sleeps. The queue is shared by every cached Spring context of
 * the JVM, so no test assumes that one consumer reads in order: where a test must know that a message was processed
 * but changed nothing, it waits for the inbox row of that message's own event id, which the consumer writes in the
 * same transaction whether or not the event was newer.
 */
class EligibilityConsumerIT extends AbstractBookingAcceptanceIT {

    private static final String DLQ = "appointments.eligibility.dlq";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;
    @Autowired EnvelopeCodec codec;

    @BeforeEach
    void emptyTheDeadLetterQueue() {
        admin.purgeQueue(DLQ, false);
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private static ObjectNode payload(UUID donor, String userId, boolean eligible, LocalDate next, boolean complete) {
        ObjectNode p = JSON.createObjectNode();
        p.put("donorId", donor.toString());
        if (userId != null) {
            p.put("userId", userId);
        }
        p.put("eligible", eligible);
        if (next != null) {
            p.put("nextEligibleDate", next.toString());
        }
        p.put("profileComplete", complete);
        return p;
    }

    private static Envelope envelope(UUID eventId, UUID donor, long version, ObjectNode payload) {
        return new Envelope(eventId, "donors.eligibility.changed", donor.toString(), version, Instant.now(), 1,
                "corr-" + UUID.randomUUID(), null, null, "ms-donors", payload);
    }

    private static Envelope event(UUID donor, String userId, boolean eligible, LocalDate next, long version) {
        return envelope(UUID.randomUUID(), donor, version, payload(donor, userId, eligible, next, true));
    }

    private void publish(Envelope envelope) {
        publishRaw(codec.write(envelope), envelope.eventId().toString());
    }

    private void publishRaw(byte[] body, String messageId) {
        MessageProperties props = new MessageProperties();
        props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        props.setMessageId(messageId);
        rabbit.send("yawar.events", "donors.eligibility.changed", new Message(body, props));
    }

    private Map<String, Object> row(UUID donor) {
        return jdbc.sql("SELECT user_id, eligible, next_date, profile_complete, aggregate_version FROM eligibility "
                + "WHERE donor_id = ?").param(donor).query().listOfRows().stream().findFirst().orElse(null);
    }

    private void awaitVersion(UUID donor, long version) {
        await().atMost(PATIENCE).until(() -> {
            Map<String, Object> r = row(donor);
            return r != null && ((Number) r.get("aggregate_version")).longValue() >= version;
        });
    }

    /** Every given event has been processed by some consumer (its inbox row is committed with its effect). */
    private void awaitInbox(UUID... eventIds) {
        await().atMost(PATIENCE).until(() -> {
            for (UUID eventId : eventIds) {
                if (inboxRows(eventId) == 0) {
                    return false;
                }
            }
            return true;
        });
    }

    private long inboxRows(UUID eventId) {
        return jdbc.sql("SELECT count(*) FROM inbox WHERE event_id = ?").param(eventId).query(Long.class).single();
    }

    // --- the gap this closes --------------------------------------------------------------------------------------

    @Test
    void aDonorTurnedAwayAsNotReadyCanBookOnceTheEligibilityEventHasArrived() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        UUID donor = UUID.randomUUID();
        String user = UUID.randomUUID().toString();

        expectProblem(book(user, slot, key()), 409, "donor-not-ready").andExpect(header().string("Retry-After", "5"));

        publish(event(donor, user, true, null, 1));
        awaitVersion(donor, 1);

        UUID appointment = idOf(book(user, slot, key()).andExpect(status().isCreated()));
        assertThat(jdbc.sql("SELECT donor_id FROM appointment WHERE id = ?").param(appointment).query(UUID.class)
                .single()).isEqualTo(donor);
        assertThat(booked(slot)).isEqualTo(1);
    }

    @Test
    void aDeferredDonorIsHeldBackUntilALaterEventSaysEligible() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID soon = slotId(point, TODAY.plusDays(1), "14:00");
        UUID donor = UUID.randomUUID();
        String user = UUID.randomUUID().toString();

        publish(event(donor, user, false, TODAY.plusDays(5), 1));
        awaitVersion(donor, 1);
        expectProblem(book(user, soon, key()), 422, "not-eligible");

        publish(event(donor, user, true, null, 2));
        awaitVersion(donor, 2);
        book(user, soon, key()).andExpect(status().isCreated());
    }

    // --- idempotency and order ------------------------------------------------------------------------------------

    @Test
    void theSameEventDeliveredThreeTimesChangesNothingAfterTheFirst() {
        UUID donor = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        Envelope first = envelope(eventId, donor, 1, payload(donor, "sub-" + donor, true, null, true));
        publish(first);
        publish(first);
        publish(first);
        awaitVersion(donor, 1);

        // Same event id again, but with content that would change the row if it were applied: the inbox stops it.
        Envelope tampered = envelope(eventId, donor, 2, payload(donor, "sub-" + donor, false, null, true));
        publish(tampered);
        publish(tampered);
        // A message of its own, published after them, tells that the queue moved on.
        Envelope next = event(UUID.randomUUID(), "sub-next", true, null, 1);
        publish(next);
        awaitInbox(next.eventId());

        Map<String, Object> stored = row(donor);
        assertThat(((Number) stored.get("aggregate_version")).longValue()).isEqualTo(1);
        assertThat(stored.get("eligible")).isEqualTo(true);
        assertThat(inboxRows(eventId)).isEqualTo(1);
    }

    @Test
    void anOlderOrEqualVersionNeverReplacesANewerOneWhateverTheDeliveryOrder() {
        UUID donor = UUID.randomUUID();
        String user = "sub-" + donor;

        publish(event(donor, user, false, TODAY.plusDays(9), 3));
        awaitVersion(donor, 3);

        // Published only now, so that they really are older or equal whichever consumer reads them; each is
        // awaited by its own event id (the inbox row is written even when the event is not applied).
        Envelope older = event(donor, user, true, null, 1);
        Envelope old = event(donor, user, true, null, 2);
        Envelope equal = event(donor, user, true, null, 3); // equal version, different event id: ignored too
        publish(older);
        publish(old);
        publish(equal);
        awaitInbox(older.eventId(), old.eventId(), equal.eventId());

        Map<String, Object> stored = row(donor);
        assertThat(((Number) stored.get("aggregate_version")).longValue()).isEqualTo(3);
        assertThat(stored.get("eligible")).isEqualTo(false);
        assertThat(stored.get("next_date")).hasToString(TODAY.plusDays(9).toString());
    }

    // --- the subject --------------------------------------------------------------------------------------------

    @Test
    void anAnonymizedDonorLosesTheSubjectAndCanNoLongerBook() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        UUID donor = UUID.randomUUID();
        String user = UUID.randomUUID().toString();
        publish(event(donor, user, true, null, 1));
        awaitVersion(donor, 1);

        publish(event(donor, null, false, null, 2));
        awaitVersion(donor, 2);

        assertThat(row(donor).get("user_id")).isNull();
        expectProblem(book(user, slot, key()), 409, "donor-not-ready");
        assertThat(appointmentRows()).isZero();
    }

    @Test
    void aSubjectMovingToAnotherDonorIsAppliedAndTheOldRowLosesIt() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        UUID oldDonor = UUID.randomUUID();
        UUID newDonor = UUID.randomUUID();
        String user = UUID.randomUUID().toString();
        publish(event(oldDonor, user, true, null, 1));
        awaitVersion(oldDonor, 1);

        publish(event(newDonor, user, true, null, 1));
        awaitVersion(newDonor, 1);

        assertThat(row(oldDonor).get("user_id")).isNull();
        assertThat(row(newDonor).get("user_id")).isEqualTo(user);
        UUID appointment = idOf(book(user, slot, key()).andExpect(status().isCreated()));
        assertThat(jdbc.sql("SELECT donor_id FROM appointment WHERE id = ?").param(appointment).query(UUID.class)
                .single()).isEqualTo(newDonor);
        assertThat(admin.getQueueInfo(DLQ).getMessageCount()).as("nothing ended in the dead-letter queue").isZero();
    }

    // --- poison -------------------------------------------------------------------------------------------------

    @Test
    void poisonMessagesGoStraightToTheDeadLetterQueueAndDoNotBlockTheQueue() {
        UUID goodDonor = UUID.randomUUID();
        UUID brokenDonor = UUID.randomUUID();
        String secretSubject = "sub-secret-" + UUID.randomUUID();
        // 1: not an envelope at all
        publishRaw("this is not json".getBytes(StandardCharsets.UTF_8), UUID.randomUUID().toString());
        // 2: a valid envelope whose payload breaks the contract (eligible is not a boolean)
        ObjectNode broken = payload(brokenDonor, secretSubject, true, null, true);
        broken.put("eligible", "perhaps");
        publish(envelope(UUID.randomUUID(), brokenDonor, 1, broken));
        // 3: a valid envelope of the right type with an unsupported schema version
        publish(new Envelope(UUID.randomUUID(), "donors.eligibility.changed", brokenDonor.toString(), 1,
                Instant.now(), 2, "corr-x", null, null, "ms-donors", payload(brokenDonor, null, true, null, true)));
        // and then a good one: the queue must still flow
        publish(event(goodDonor, "sub-" + goodDonor, true, null, 1));

        awaitVersion(goodDonor, 1);
        List<Message> dead = new ArrayList<>();
        await().atMost(PATIENCE).until(() -> {
            Message m = rabbit.receive(DLQ);
            if (m != null) {
                dead.add(m);
            }
            return dead.size() >= 3;
        });

        assertThat(dead).hasSize(3);
        assertThat(dead).allSatisfy(m -> {
            // dead-lettered on the first delivery: no retries for a message that can never succeed
            assertThat(((Number) m.getMessageProperties().getHeader(BaseConsumer.HEADER_ATTEMPTS)).longValue())
                    .isEqualTo(1);
            String error = m.getMessageProperties().getHeader(BaseConsumer.HEADER_ERROR);
            assertThat(error).isNotBlank().doesNotContain(secretSubject).doesNotContain(brokenDonor.toString());
        });
        assertThat(row(brokenDonor)).isNull();
        assertThat(admin.getQueueInfo("appointments.eligibility.retry").getMessageCount()).isZero();
    }
}
