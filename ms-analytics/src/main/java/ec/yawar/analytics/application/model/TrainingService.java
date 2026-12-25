package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.forecast.DemandHistory;
import java.time.Clock;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Runs one training. It is called for one run at a time (the queue of the trainings has a single active consumer),
 * and a run delivered again does no harm: a finished one is left alone, and one that was cut goes on from what it had
 * already written.
 */
@Service
public class TrainingService {

    private final RunStore runs;
    private final ModelStore models;
    private final DemandHistory history;
    private final Clock clock;

    public TrainingService(RunStore runs, ModelStore models, DemandHistory history, Clock clock) {
        this.runs = runs;
        this.models = models;
        this.history = history;
        this.clock = clock;
    }

    /**
     * Trains the dataset of the run with the whole weeks there are, keeps the result as a new version, makes it the
     * current one only if it is better over the same weeks, and leaves the forecast of today in force. A failure ends
     * the run as FAILED; it is never thrown.
     */
    public void run(UUID runId) {
        // Nothing yet.
    }
}
