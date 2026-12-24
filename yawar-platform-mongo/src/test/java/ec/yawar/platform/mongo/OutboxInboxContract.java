package ec.yawar.platform.mongo;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.inbox.IdempotentInbox;
import ec.yawar.platform.outbox.MessageRelay;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import ec.yawar.platform.outbox.Purge;
import ec.yawar.platform.tracing.Correlation;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.slf4j.MDC;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.json.JsonMapper;

/**
 * What a service may rely on whatever its database is. The same tests run against the PostgreSQL implementation of
 * yawar-platform and against the MongoDB one, through the interfaces only; a difference between the two engines
 * fails here.
 */
abstract class OutboxInboxContract {

    static final String PRODUCER = "contract-it";
    private static final String TRACEPARENT = "00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01";

    final ObjectMapper mapper = JsonMapper.builder().build();
    final EnvelopeCodec codec = new EnvelopeCodec(mapper);
    final RabbitFixture rabbit = RabbitFixture.shared();

    abstract Outbox outbox();

    abstract IdempotentInbox inbox();

    abstract MessageRelay relay(RabbitTemplate publisher);

    abstract Purge purge();

    abstract TransactionTemplate tx();

    /** Messages the relay still has to publish. */
    abstract long pending();

    abstract void clear();

    @BeforeEach
    void emptyStore() {
        clear();
    }

    @AfterEach
    void clearMdc() {
        MDC.clear();
    }

    private UUID append(OutboxMessage message) {
        return tx().execute(status -> outbox().append(message));
    }

    /** One delivery in a transaction of its own. @return whether it was new */
    private boolean received(UUID eventId, String consumer) {
        return Boolean.TRUE.equals(tx().execute(status -> inbox().markReceived(eventId, consumer, "x.happened")));
    }

    @Test
    void aCommittedMessageIsPublishedOnceWithItsEnvelope() {
        String queue = rabbit.captureQueue("contract.published");
        MDC.put(Correlation.MDC_CORRELATION_ID, "req-77");
        MDC.put(Correlation.MDC_TRACEPARENT, TRACEPARENT);
        UUID id = append(OutboxMessage.event("contract.published", "thing", "T-1", 4, Map.of("thingId", "T-1"))
                .withCausationId("cmd-9"));
        MDC.clear();
        MessageRelay relay = relay(rabbit.publisher());

        assertThat(relay.relayOnce()).as("first run").isEqualTo(1);
        assertThat(relay.relayOnce()).as("second run").isZero();

        Message message = rabbit.reader().receive(queue, 2000);
        assertThat(message).as("the message in the queue").isNotNull();
        assertThat(rabbit.reader().receive(queue, 300)).as("a second copy").isNull();
        Envelope envelope = codec.read(message.getBody());
        assertThat(envelope.eventId()).isEqualTo(id);
        assertThat(envelope.eventType()).isEqualTo("contract.published");
        assertThat(envelope.aggregateId()).isEqualTo("T-1");
        assertThat(envelope.aggregateVersion()).isEqualTo(4);
        assertThat(envelope.schemaVersion()).isEqualTo(1);
        assertThat(envelope.correlationId()).isEqualTo("req-77");
        assertThat(envelope.causationId()).isEqualTo("cmd-9");
        assertThat(envelope.traceparent()).isEqualTo(TRACEPARENT);
        assertThat(envelope.producer()).isEqualTo(PRODUCER);
        assertThat(envelope.occurredAt()).isNotNull();
        assertThat(envelope.payload().get("thingId").asString()).isEqualTo("T-1");
        assertThat(message.getMessageProperties().getMessageId()).isEqualTo(id.toString());
        assertThat(message.getMessageProperties().getType()).isEqualTo("contract.published");
        assertThat(message.getMessageProperties().<String>getHeader(Correlation.AMQP_HEADER)).isEqualTo("req-77");
        assertThat(message.getMessageProperties().<String>getHeader(Correlation.TRACEPARENT))
                .isEqualTo(TRACEPARENT);
        assertThat(pending()).isZero();
    }

    @Test
    void aRolledBackTransactionPublishesNothing() {
        String queue = rabbit.captureQueue("contract.rollback");

        assertThatThrownBy(() -> tx().executeWithoutResult(status -> {
            outbox().append(OutboxMessage.event("contract.rollback", "thing", "T-2", 1, Map.of()));
            throw new IllegalStateException("business rule failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(pending()).isZero();
        assertThat(relay(rabbit.publisher()).relayOnce()).isZero();
        assertThat(rabbit.reader().receive(queue, 300)).isNull();
    }

    @Test
    void appendOutsideATransactionIsRejected() {
        assertThatThrownBy(() -> outbox().append(OutboxMessage.event("contract.none", "thing", "T-3", 1, Map.of())))
                .isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("transaction");
        assertThat(pending()).isZero();
    }

    @Test
    void aCommandNobodyReceivesStaysPendingAndDoesNotBlockTheNextMessage() {
        String queue = rabbit.captureQueue("contract.after");
        append(OutboxMessage.command("contract.nobody", "thing", "T-4", 1, Map.of()));
        UUID event = append(OutboxMessage.event("contract.after", "thing", "T-4", 2, Map.of()));

        assertThat(relay(rabbit.publisher()).relayOnce()).isEqualTo(1);

        assertThat(codec.read(rabbit.reader().receive(queue, 2000).getBody()).eventId()).isEqualTo(event);
        assertThat(pending()).as("the command waits for its queue").isEqualTo(1);
    }

    @Test
    void anEventWithoutSubscribersCountsAsPublished() {
        append(OutboxMessage.event("contract.nobody.subscribes", "thing", "T-5", 1, Map.of()));

        assertThat(relay(rabbit.publisher()).relayOnce()).isEqualTo(1);

        assertThat(pending()).isZero();
    }

    @Test
    void whileTheBrokerIsDownTheMessageIsKeptAndNotRetriedAtOnce() {
        append(OutboxMessage.event("contract.down", "thing", "T-6", 1, Map.of()));

        assertThat(relay(RabbitFixture.publisherToABrokerThatIsDown()).relayOnce()).isZero();

        assertThat(pending()).as("nothing is lost").isEqualTo(1);
        assertThat(relay(rabbit.publisher()).relayOnce()).as("the first retry is one second away").isZero();
        assertThat(pending()).isEqualTo(1);
    }

    @Test
    void aDeliveryIsNewOncePerConsumer() {
        UUID eventId = UUID.randomUUID();

        assertThat(received(eventId, "one.queue")).isTrue();
        assertThat(received(eventId, "one.queue")).isFalse();
        assertThat(received(eventId, "other.queue")).isTrue();
        assertThat(received(UUID.randomUUID(), "one.queue")).isTrue();
    }

    @Test
    void aDuplicateInsideTheSameTransactionDoesNotBreakIt() {
        UUID eventId = UUID.randomUUID();
        tx().executeWithoutResult(s -> inbox().markReceived(eventId, "one.queue", "x.happened"));

        UUID appended = tx().execute(s -> {
            assertThat(inbox().markReceived(eventId, "one.queue", "x.happened")).isFalse();
            return outbox().append(OutboxMessage.event("contract.still.works", "thing", "T-7", 1, Map.of()));
        });

        assertThat(appended).isNotNull();
        assertThat(pending()).isEqualTo(1);
    }

    @Test
    void aDeliveryWhoseTransactionFailedIsNewAgain() {
        UUID eventId = UUID.randomUUID();

        assertThatThrownBy(() -> tx().executeWithoutResult(s -> {
            inbox().markReceived(eventId, "one.queue", "x.happened");
            throw new IllegalStateException("handler failed");
        })).isInstanceOf(IllegalStateException.class);

        assertThat(received(eventId, "one.queue")).isTrue();
    }

    @Test
    void thePurgeKeepsWhatIsRecentAndWhatIsPending() {
        append(OutboxMessage.event("contract.nobody.subscribes", "thing", "T-8", 1, Map.of()));
        assertThat(relay(rabbit.publisher()).relayOnce()).isEqualTo(1);
        append(OutboxMessage.command("contract.nobody", "thing", "T-8", 2, Map.of()));
        UUID eventId = UUID.randomUUID();
        tx().executeWithoutResult(s -> inbox().markReceived(eventId, "one.queue", "x.happened"));

        assertThat(purge().purge()).isZero();

        assertThat(pending()).isEqualTo(1);
        assertThat(received(eventId, "one.queue")).isFalse();
    }
}
