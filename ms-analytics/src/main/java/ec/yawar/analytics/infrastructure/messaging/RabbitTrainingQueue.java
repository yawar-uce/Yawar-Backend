package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.TrainingQueue;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import ec.yawar.platform.envelope.Exchanges;
import ec.yawar.platform.support.PublisherConfirms;
import ec.yawar.platform.support.SafeErrors;
import java.time.Duration;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.connection.CorrelationData;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import tools.jackson.databind.node.ObjectNode;

/**
 * The command {@code analytics.train}, from the service to itself through the queue {@code analytics.training}. A
 * training counts as asked for only when the broker confirmed the message and did not return it.
 */
public class RabbitTrainingQueue implements TrainingQueue {

    public static final String QUEUE = "analytics.training";
    public static final String COMMAND = "analytics.train";
    static final String PRODUCER = "ms-analytics";

    private final RabbitTemplate template;
    private final EnvelopeCodec codec;
    private final Duration confirmTimeout;

    RabbitTrainingQueue(ConnectionFactory connectionFactory, EnvelopeCodec codec, Duration confirmTimeout) {
        this.template = PublisherConfirms.mandatoryTemplate(connectionFactory);
        this.codec = codec;
        this.confirmTimeout = confirmTimeout;
    }

    @Override
    public void ask(TrainingRun run) {
        ObjectNode payload = codec.mapper().createObjectNode();
        payload.put("runId", run.id().toString());
        payload.put("dataset", run.dataset().name());
        payload.put("trigger", run.trigger().name());
        // The id of the message is the id of the run: asking twice is the same message.
        Envelope envelope = new Envelope(run.id(), COMMAND, run.id().toString(), 1, run.requestedAt(), 1,
                run.id().toString(), null, null, PRODUCER, payload);
        Message message = MessageBuilder.withBody(codec.write(envelope))
                .setContentType("application/json")
                .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                .setMessageId(run.id().toString())
                .build();
        CorrelationData correlation = new CorrelationData();
        PublisherConfirms.Result result;
        try {
            template.send(Exchanges.COMMANDS, COMMAND, message, correlation);
            result = PublisherConfirms.await(correlation, System.nanoTime() + confirmTimeout.toNanos());
        } catch (RuntimeException e) {
            result = new PublisherConfirms.Result(PublisherConfirms.Outcome.FAILED, SafeErrors.describe(e));
        }
        if (!result.confirmed()) {
            throw new AnalyticsUnavailableException("The training could not be queued (" + result.reason() + ")", null);
        }
    }
}
