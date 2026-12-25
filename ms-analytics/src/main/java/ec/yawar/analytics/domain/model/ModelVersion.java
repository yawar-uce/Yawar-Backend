package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.Instant;
import java.util.UUID;

/**
 * The result of one training, numbered within its dataset.
 *
 * @param runId the training run that produced it
 */
public record ModelVersion(Dataset dataset, int version, ModelStatus status, Instant trainedAt, UUID runId,
        TrainedModel model) {

    /** This version once another one took its place. */
    public ModelVersion replaced() {
        return new ModelVersion(dataset, version, ModelStatus.REPLACED, trainedAt, runId, model);
    }
}
