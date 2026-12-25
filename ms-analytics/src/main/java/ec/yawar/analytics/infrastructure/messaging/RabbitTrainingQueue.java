package ec.yawar.analytics.infrastructure.messaging;

import ec.yawar.analytics.application.model.TrainingQueue;
import ec.yawar.analytics.domain.model.TrainingRun;

/** The command {@code analytics.train}, from the service to itself through the queue {@code analytics.training}. */
public class RabbitTrainingQueue implements TrainingQueue {

    public static final String QUEUE = "analytics.training";
    public static final String COMMAND = "analytics.train";
    static final String PRODUCER = "ms-analytics";

    @Override
    public void ask(TrainingRun run) {
        // Nothing yet.
    }
}
