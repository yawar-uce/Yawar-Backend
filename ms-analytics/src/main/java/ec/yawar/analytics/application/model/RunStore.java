package ec.yawar.analytics.application.model;

import ec.yawar.analytics.domain.model.TrainingRun;
import java.util.Optional;
import java.util.UUID;

/**
 * Where the training runs are kept. Both methods throw
 * {@link ec.yawar.analytics.application.indicators.AnalyticsUnavailableException} when the database cannot answer now.
 */
public interface RunStore {

    /** Writes the run as it is now. A run never goes back: an older state written late does not win. */
    void save(TrainingRun run);

    Optional<TrainingRun> find(UUID id);
}
