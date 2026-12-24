package ec.yawar.platform.mongo.it;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerTopology;
import ec.yawar.platform.mongo.MongoIdempotentInbox;
import ec.yawar.platform.mongo.MongoOutbox;
import ec.yawar.platform.mongo.TestContainers;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.data.mongodb.core.query.Criteria;
import org.springframework.data.mongodb.core.query.Query;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import tools.jackson.databind.ObjectMapper;

/**
 * A MongoDB service from end to end: the unchanged {@link BaseConsumer} of yawar-platform, the MongoDB inbox and
 * outbox and the scheduled relay, on a real replica set and a real RabbitMQ. The waits are for the broker to
 * deliver, never for a clock.
 */
@SpringBootTest(classes = MongoPlatformTestApplication.class)
class MongoPlatformIT {

    private static final Duration PATIENCE = Duration.ofSeconds(15);

    @DynamicPropertySource
    static void containers(DynamicPropertyRegistry registry) {
        registry.add("spring.mongodb.uri", () -> TestContainers.mongoUri("platform_it"));
        registry.add("spring.rabbitmq.addresses", TestContainers::amqpUri);
    }

    @Autowired MongoTemplate mongo;
    @Autowired RabbitTemplate rabbit;
    @Autowired RabbitAdmin admin;
    @Autowired EnvelopeCodec codec;
    @Autowired ObjectMapper mapper;
    @Autowired MongoPlatformTestApplication.ItConsumer consumer;

    private UUID deliver(int times, String correlationId, Map<String, Object> payload) {
        UUID eventId = UUID.randomUUID();
        Envelope envelope = new Envelope(eventId, "it.mongo.consumer.happened", "A-1", 1, Instant.now(), 1,
                correlationId, null, null, "another-service", mapper.valueToTree(payload));
        for (int i = 0; i < times; i++) {
            MessageProperties props = new MessageProperties();
            props.setContentType(MessageProperties.CONTENT_TYPE_JSON);
            props.setMessageId(eventId.toString());
            rabbit.send(Exchanges.EVENTS, "it.mongo.consumer.happened", new Message(codec.write(envelope), props));
        }
        return eventId;
    }

    private long effects(UUID eventId) {
        return mongo.count(Query.query(Criteria.where("eventId").is(eventId.toString())),
                MongoPlatformTestApplication.EFFECTS);
    }

    private long inbox(UUID eventId) {
        return mongo.count(Query.query(Criteria.where("eventId").is(eventId.toString())),
                MongoIdempotentInbox.COLLECTION);
    }

    /** The queue is read in order by one consumer: when a later event has its effect, the earlier ones were read. */
    private void waitUntilEverythingBeforeWasRead() {
        UUID marker = deliver(1, "marker", Map.of());
        await().atMost(PATIENCE).until(() -> effects(marker) == 1);
    }

    @Test
    void theSameEventDeliveredThreeTimesHasOneEffect() {
        UUID eventId = deliver(3, "req-1", Map.of());

        waitUntilEverythingBeforeWasRead();

        assertThat(effects(eventId)).as("effects").isEqualTo(1);
        assertThat(inbox(eventId)).as("inbox documents").isEqualTo(1);
        assertThat(consumer.handled.get(eventId).get()).as("times the handler ran").isEqualTo(1);
    }

    @Test
    void aHandlerThatFailsLeavesNoEffectNoInboxDocumentAndNoMessage() {
        UUID eventId = deliver(1, "req-2", Map.of("poison", true, "emit", true));

        Message dead = await().atMost(PATIENCE).until(
                () -> rabbit.receive(ConsumerTopology.dlq(MongoPlatformTestApplication.CONSUMER_QUEUE)),
                message -> message != null);

        assertThat(dead.getMessageProperties().getMessageId()).isEqualTo(eventId.toString());
        assertThat(dead.getMessageProperties().<String>getHeader(BaseConsumer.HEADER_ERROR)).isNotBlank();
        assertThat(consumer.handled.get(eventId).get()).as("the handler did run").isEqualTo(1);
        assertThat(effects(eventId)).as("effects after the rollback").isZero();
        assertThat(inbox(eventId)).as("inbox documents after the rollback").isZero();
        assertThat(mongo.count(Query.query(Criteria.where("aggregateId").is("A-1").and("eventType")
                .is("it.mongo.caused").and("traceContext").regex(eventId.toString())), MongoOutbox.COLLECTION))
                .as("outbox documents after the rollback").isZero();
    }

    @Test
    void aMessageThatFailsTwiceIsAppliedOnceWhenItSucceeds() {
        UUID eventId = deliver(1, "req-3", Map.of("failTimes", 2));

        await().atMost(PATIENCE).until(() -> effects(eventId) == 1);

        assertThat(consumer.handled.get(eventId).get()).as("deliveries").isEqualTo(3);
        assertThat(effects(eventId)).isEqualTo(1);
        assertThat(inbox(eventId)).isEqualTo(1);
    }

    @Test
    void whatAHandlerEmitsIsPublishedByTheRelayWithTheSameCorrelation() {
        Queue capture = new Queue("it.capture." + UUID.randomUUID(), false, true, false);
        admin.declareQueue(capture);
        admin.declareBinding(BindingBuilder.bind(capture).to(new TopicExchange(Exchanges.EVENTS))
                .with("it.mongo.caused"));

        UUID eventId = deliver(1, "req-4", Map.of("emit", true));

        Envelope caused = await().atMost(PATIENCE).until(() -> {
            Message message;
            while ((message = rabbit.receive(capture.getName())) != null) {
                Envelope envelope = codec.read(message.getBody());
                if (eventId.toString().equals(envelope.causationId())) {
                    return envelope;
                }
            }
            return null;
        }, envelope -> envelope != null);
        assertThat(caused.correlationId()).isEqualTo("req-4");
        assertThat(caused.producer()).isEqualTo("platform-mongo-it");
        assertThat(effects(eventId)).isEqualTo(1);
    }
}
