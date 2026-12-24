package ec.yawar.platform.mongo;

import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.outbox.MessageRelay;
import java.time.Clock;
import java.time.Duration;
import java.util.List;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.data.mongodb.core.MongoTemplate;

/** Publishes the pending documents of the MongoDB outbox to RabbitMQ. */
public class MongoOutboxRelay implements MessageRelay {

    private final MongoTemplate mongo;
    private final RabbitTemplate rabbitTemplate;
    private final EnvelopeCodec codec;
    private final String producer;
    private final int batchSize;
    private final Duration confirmTimeout;
    private final Duration lease;
    private final Clock clock;

    /**
     * @param rabbitTemplate a dedicated template with {@code mandatory=true}
     * @param lease          how long a relay keeps the messages it took; longer than {@code confirmTimeout}
     */
    public MongoOutboxRelay(MongoTemplate mongo, RabbitTemplate rabbitTemplate, EnvelopeCodec codec, String producer,
                            int batchSize, Duration confirmTimeout, Duration lease, Clock clock) {
        this.mongo = mongo;
        this.rabbitTemplate = rabbitTemplate;
        this.codec = codec;
        this.producer = producer;
        this.batchSize = batchSize;
        this.confirmTimeout = confirmTimeout;
        this.lease = lease;
        this.clock = clock;
    }

    @Override
    public void verifyPublisherConfirms() {
    }

    @Override
    public int relayOnce() {
        return 0;
    }

    /** Takes one batch for this relay. @return the ids taken, the oldest first */
    List<String> claim() {
        return List.of();
    }
}
