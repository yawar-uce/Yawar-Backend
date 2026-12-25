package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.model.TrainingService;
import ec.yawar.platform.envelope.EnvelopeCodec;
import org.springframework.amqp.core.Message;

/** Takes the trainings of the queue {@code analytics.training}, one at a time. */
public class TrainingConsumer {

    TrainingConsumer(TrainingService training, EnvelopeCodec codec, DeadLetters deadLetters) {
        // Nothing yet.
    }

    public void onMessage(Message message) {
        // Nothing yet.
    }
}
