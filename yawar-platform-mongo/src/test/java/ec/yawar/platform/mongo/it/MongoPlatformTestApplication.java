package ec.yawar.platform.mongo.it;

import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.inbox.BaseConsumer;
import ec.yawar.platform.inbox.ConsumerSupport;
import ec.yawar.platform.inbox.ConsumerTopology;
import ec.yawar.platform.inbox.NonRetryableMessageException;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.bson.Document;
import org.springframework.amqp.core.Declarables;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.context.annotation.Bean;
import org.springframework.data.mongodb.core.MongoTemplate;
import org.springframework.stereotype.Component;

/** Minimal MongoDB service of the integration tests: one unchanged {@link BaseConsumer} that writes an effect. */
@SpringBootApplication
public class MongoPlatformTestApplication {

    static final String CONSUMER_QUEUE = "it.mongo.consumer";
    static final String EFFECTS = "it_effect";

    @Bean
    Declarables itConsumerTopology() {
        return ConsumerTopology.declare(CONSUMER_QUEUE, ConsumerTopology.events(), Duration.ofMillis(300),
                "it.mongo.consumer.#");
    }

    /**
     * Payload {@code {"failTimes": n}} fails the first n deliveries; {@code {"poison": true}} throws a non-retryable
     * error after writing; {@code {"emit": true}} appends {@code it.mongo.caused} to the outbox.
     */
    @Component
    static class ItConsumer extends BaseConsumer {

        final Map<UUID, AtomicInteger> handled = new ConcurrentHashMap<>();
        private final MongoTemplate mongo;
        private final Outbox outbox;

        ItConsumer(ConsumerSupport support, MongoTemplate mongo, Outbox outbox) {
            super(support);
            this.mongo = mongo;
            this.outbox = outbox;
        }

        @Override
        public String queue() {
            return CONSUMER_QUEUE;
        }

        @Override
        protected void handle(Envelope envelope) {
            int time = handled.computeIfAbsent(envelope.eventId(), k -> new AtomicInteger()).incrementAndGet();
            // No unique key on purpose: an effect applied twice must show as two documents.
            mongo.insert(new Document("eventId", envelope.eventId().toString()), EFFECTS);
            if (envelope.payload().path("emit").asBoolean(false)) {
                outbox.append(OutboxMessage.event("it.mongo.caused", "x", envelope.aggregateId(), 1, Map.of()));
            }
            if (envelope.payload().path("poison").asBoolean(false)) {
                throw new NonRetryableMessageException("poison");
            }
            if (time <= envelope.payload().path("failTimes").asInt(0)) {
                throw new IllegalStateException("simulated failure " + time);
            }
        }
    }
}
