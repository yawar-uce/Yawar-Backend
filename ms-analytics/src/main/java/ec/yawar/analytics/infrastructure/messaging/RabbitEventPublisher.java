package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.publication.EventPublisher;
import ec.yawar.analytics.application.publication.PublicationFailedException;
import ec.yawar.analytics.domain.publication.Publication;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.support.PublisherConfirms;
import ec.yawar.platform.support.SafeErrors;
import ec.yawar.platform.tracing.Correlation;
import java.time.Duration;
import java.util.Date;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * The events of the service, in the Yawar envelope, to the exchange {@code yawar.events} with the type as routing
 * key. A message counts as published when the broker confirmed it. One that no queue takes yet counts too, as in
 * the outbox of the other services: an event is for whoever listens, and there may be nobody.
 */
public class RabbitEventPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(RabbitEventPublisher.class);

    private final RabbitTemplate template;
    private final EnvelopeCodec codec;
    private final Duration confirmTimeout;

    RabbitEventPublisher(ConnectionFactory connectionFactory, EnvelopeCodec codec, Duration confirmTimeout) {
        this.template = PublisherConfirms.mandatoryTemplate(connectionFactory);
        this.codec = codec;
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public void publish(Publication publication) {
        CorrelationData correlation = new CorrelationData(publication.eventId().toString());
        PublisherConfirms.Result result;
        try {
            template.send(Exchanges.EVENTS, publication.eventType(), message(publication), correlation);
            result = PublisherConfirms.await(correlation, System.nanoTime() + confirmTimeout.toNanos());
        } catch (RuntimeException e) {
            result = new PublisherConfirms.Result(PublisherConfirms.Outcome.FAILED, SafeErrors.describe(e));
        }
        switch (result.outcome()) {
            case CONFIRMED -> { }
            case UNROUTABLE -> log.warn("Event {} ({}) has no subscriber queue yet; considered published",
                    publication.eventId(), publication.eventType());
            case FAILED -> throw new PublicationFailedException(result.reason());
        }
    }

    private Message message(Publication publication) {
        Envelope envelope = new Envelope(publication.eventId(), publication.eventType(), publication.aggregateId(),
                publication.aggregateVersion(), publication.occurredAt(), 1, publication.correlationId(), null, null,
                RabbitTrainingQueue.PRODUCER, codec.mapper().valueToTree(publication.payload()));
        MessageProperties properties = new MessageProperties();
        properties.setContentType(MessageProperties.CONTENT_TYPE_JSON);
        properties.setContentEncoding("UTF-8");
        properties.setDeliveryMode(MessageDeliveryMode.PERSISTENT);
        properties.setMessageId(publication.eventId().toString());
        properties.setType(publication.eventType());
        properties.setAppId(RabbitTrainingQueue.PRODUCER);
        properties.setTimestamp(Date.from(publication.occurredAt()));
        properties.setHeader(Correlation.AMQP_HEADER, publication.correlationId());
        return new Message(codec.write(envelope), properties);
    }
}
