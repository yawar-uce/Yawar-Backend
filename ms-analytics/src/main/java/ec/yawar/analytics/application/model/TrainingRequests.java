package ec.yawar.analytics.application.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.time.Clock;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Asks for trainings. A run is written first, QUEUED, and then put on the queue; the id of the run is computed from
 * what was asked (the Idempotency-Key, or the dataset and the week), so the same request made twice, by the same
 * replica or by two, is one run.
 */
@Service
public class TrainingRequests {

    private final RunStore runs;
    private final TrainingQueue queue;
    private final Clock clock;

    public TrainingRequests(RunStore runs, TrainingQueue queue, Clock clock) {
        this.runs = runs;
        this.queue = queue;
        this.clock = clock;
    }

    /**
     * A training asked for through the API. The same key gives the same run; while that run still waits it is put on
     * the queue again, in case the first time it did not get there.
     *
     * @throws IdempotencyKeyReusedException the key was used for another dataset
     */
    public TrainingRun request(String idempotencyKey, Dataset dataset) {
        return null;
    }

    /** The training of this week of a dataset: however many times it is asked for in the week, it is one run. */
    public TrainingRun weekly(Dataset dataset) {
        return null;
    }

    public Optional<TrainingRun> find(UUID id) {
        return Optional.empty();
    }
}
