package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.TrainingService;
import ec.yawar.analytics.application.publication.PublicationRelay;
import ec.yawar.platform.envelope.Envelope;
import ec.yawar.platform.envelope.EnvelopeCodec;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.AmqpRejectAndDontRequeueException;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.rabbit.annotation.RabbitListener;

/**
 * Takes the trainings of the queue {@code analytics.training}, one at a time. The queue has a single active consumer,
 * so with several replicas only one of them trains, and the others take over if it goes away.
 *
 * <p>A run that ended, well or badly, is acknowledged. When not even the state of the run could be read or written
 * (the database is away), the message is rejected: it waits in {@code analytics.training.retry} and comes back. A
 * message that is not a training is moved to {@code analytics.training.dlq}.
 *
 * <p>After a training the relay runs at once, so what the training has to tell the other services does not wait for
 * the next round.
 */
public class TrainingConsumer {

    private static final Logger log = LoggerFactory.getLogger(TrainingConsumer.class);

    private final TrainingService training;
    private final EnvelopeCodec codec;
    private final DeadLetters deadLetters;
    private final PublicationRelay relay;

    TrainingConsumer(TrainingService training, EnvelopeCodec codec, DeadLetters deadLetters,
            PublicationRelay relay) {
        this.training = training;
        this.relay = relay;
        this.codec = codec;
        this.deadLetters = deadLetters;
    }

    @RabbitListener(queues = RabbitTrainingQueue.QUEUE, concurrency = "1")
    public void onMessage(Message message) {
        UUID runId;
        try {
            Envelope envelope = codec.read(message.getBody());
            runId = UUID.fromString(envelope.payload().path("runId").asString(""));
        } catch (RuntimeException notATraining) {
            log.error("A message of {} is not a training", RabbitTrainingQueue.QUEUE);
            if (!deadLetters.putAside(message, "not a training command")) {
                throw new AmqpRejectAndDontRequeueException("the message could not be moved to the dead letter queue");
            }
            return;
        }
        if (!training.run(runId)) {
            throw new AmqpRejectAndDontRequeueException("the state of the training run could not be read or written");
        }
        try {
            // What the training kept to be published goes out now, without waiting for the next round.
            relay.relay();
        } catch (AnalyticsUnavailableException e) {
            log.warn("What training run {} left to publish waits for the next round of the relay", runId);
        }
    }
}
