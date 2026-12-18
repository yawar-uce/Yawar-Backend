package ec.yawar.donors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.platform.envelope.Envelope;
import java.time.Duration;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.AmqpAdmin;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import tools.jackson.databind.node.ObjectNode;

/**
 * The donation event through a real RabbitMQ: queue {@code donors.donations} bound to {@code appointments.donation.
 * recorded}, idempotent inbox, retry and dead-letter queues. Delivery is awaited with Awaitility, never with sleeps,
 * and on the inbox row of each message's own event id: the queue is shared by every cached Spring context of the JVM
 * (some with another interval configured), so no test assumes which consumer reads, or in which order, and none depends
 * on the length of the interval, only on the donor having to wait.
 */
class DonationConsumerRabbitIT extends AbstractDonationIT {

    private static final String DLQ = "donors.donations.dlq";
    private static final Duration PATIENCE = Duration.ofSeconds(60);

    @Autowired RabbitTemplate rabbit;
    @Autowired AmqpAdmin admin;

    @BeforeEach
    void emptyTheDeadLetterQueue() {
        admin.purgeQueue(DLQ, false);
    }

    @Test
    void aDonationPublishedToTheExchangeIsAppliedOnceByWhicheverConsumerReadsIt() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();
        Envelope event = donation(donor.id(), today);

        publish(event);
        publish(event);
        publish(event);
        awaitInbox(event.eventId());

        assertThat(lastDonation(donor.id())).isEqualTo(today);
        assertThat(inboxRows(event.eventId())).isEqualTo(1);
        // Another message of its own, published after the repeats, tells that the queue moved on past them.
        Registered next = donor("FEMALE");
        Envelope after = donation(next.id(), today);
        publish(after);
        awaitInbox(after.eventId());
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L, 2L);
        var snapshot = snapshots(donor.id()).getLast();
        assertThat(payloadOf(snapshot, "$.eligible")).isEqualTo("false");
        assertThat(LocalDate.parse(payloadOf(snapshot, "$.nextEligibleDate"))).isAfter(today);
    }

    @Test
    void aMessageThatCanNeverSucceedGoesToTheDeadLetterQueueAtOnceAndChangesNothing() throws Exception {
        Registered donor = donor("MALE");
        LocalDate today = eligibility.today();
        Map<UUID, Envelope> poison = new HashMap<>();

        Envelope missingDonor = donation(donor.id(), today);
        ((ObjectNode) missingDonor.payload()).remove("donorId");
        Envelope unknownDonor = donation(UUID.randomUUID(), today);
        Envelope future = donation(donor.id(), today.plusDays(10));
        Envelope notThisEvent = donation(donor.id(), today);
        Envelope wrongType = new Envelope(notThisEvent.eventId(), "appointments.appointment.booked",
                notThisEvent.aggregateId(), 1, notThisEvent.occurredAt(), 1, "corr-1", null, null, "ms-appointments",
                notThisEvent.payload());
        for (Envelope e : new Envelope[] {missingDonor, unknownDonor, future, wrongType}) {
            poison.put(e.eventId(), e);
            publish(e);
        }

        Set<UUID> deadLettered = awaitInDeadLetterQueue(poison.keySet());

        assertThat(deadLettered).isEqualTo(poison.keySet());
        // Straight to the dead-letter queue: no retry in between, no effect, and not remembered as processed.
        assertThat(lastDonation(donor.id())).isNull();
        assertThat(version(donor.id())).isEqualTo(1);
        assertThat(snapshotVersions(donor.id())).containsExactly(0L, 1L);
        for (UUID eventId : poison.keySet()) {
            assertThat(inboxRows(eventId)).isZero();
        }
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private void publish(Envelope envelope) {
        // Always this routing key: a message of another type that arrives by it must be rejected, not lost.
        rabbit.send("yawar.events", "appointments.donation.recorded", message(envelope));
    }

    /** The message is processed by some consumer: its inbox row is written in the transaction of its effect. */
    private void awaitInbox(UUID eventId) {
        await().atMost(PATIENCE).until(() -> inboxRows(eventId) > 0);
    }

    private Set<UUID> awaitInDeadLetterQueue(Set<UUID> expected) {
        Set<UUID> found = new HashSet<>();
        await().atMost(PATIENCE).until(() -> {
            Message message = rabbit.receive(DLQ, 500);
            if (message != null) {
                UUID id = UUID.fromString(message.getMessageProperties().getMessageId());
                if (expected.contains(id)) {
                    assertThat(message.getMessageProperties().getHeaders()).containsKey("x-yawar-error");
                    assertThat(((Number) message.getMessageProperties().getHeader("x-yawar-attempts")).longValue())
                            .isEqualTo(1L);
                    found.add(id);
                }
            }
            return found.containsAll(expected);
        });
        assertThat(consumer().queue()).isEqualTo(DLQ.substring(0, DLQ.length() - ".dlq".length()));
        return found;
    }
}
