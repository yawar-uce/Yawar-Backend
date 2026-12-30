package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.platform.inbox.ConsumerTopology;
import ec.yawar.platform.support.PublisherConfirms;
import ec.yawar.platform.support.SafeErrors;
import java.time.Duration;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;

/**
 * The dead letter queue of a queue of this service ({@code <queue>.dlq}). A message is there only when the broker confirmed
 * it and did not return it as unroutable; until then its batch is not acknowledged.
 */
class ConfirmedDeadLetters implements DeadLetters {

    /** Why the message is here; never a part of the message. The header the other services use. */
    static final String HEADER_ERROR = "x-yawar-error";

    private static final Logger log = LoggerFactory.getLogger(ConfirmedDeadLetters.class);

    private final RabbitTemplate template;
    private final Duration confirmTimeout;
    private final String source;
    private final String queue;

    /** @param source the queue whose messages are put aside */
    ConfirmedDeadLetters(ConnectionFactory connectionFactory, Duration confirmTimeout, String source) {
        this.source = source;
        this.queue = ConsumerTopology.dlq(source);
        this.template = PublisherConfirms.mandatoryTemplate(connectionFactory);
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public boolean putAside(Message message, String why) {
        message.getMessageProperties().setHeader(HEADER_ERROR, why);
        CorrelationData correlation = new CorrelationData();
        PublisherConfirms.Result result;
        try {
            template.send("", queue, message, correlation);
            result = PublisherConfirms.await(correlation, System.nanoTime() + confirmTimeout.toNanos());
        } catch (RuntimeException e) {
            result = new PublisherConfirms.Result(PublisherConfirms.Outcome.FAILED, SafeErrors.describe(e));
        }
        if (!result.confirmed()) {
            log.error("A message could not be moved to {} ({}); it will be read again", queue, result.reason());
            return false;
        }
        log.error("A message of {} was moved to {}: {}", source, queue, why);
        return true;
    }
}
