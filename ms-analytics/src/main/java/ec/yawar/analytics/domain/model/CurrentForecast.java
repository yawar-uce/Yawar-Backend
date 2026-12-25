package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.Instant;

/**
 * What the current model of a dataset says today.
 *
 * @param modelVersion the current version
 * @param trainedAt    when that version was trained
 * @param computedAt   when its methods were last fitted to the history
 * @param model        the forecast of every series
 */
public record CurrentForecast(Dataset dataset, int modelVersion, Instant trainedAt, Instant computedAt,
        TrainedModel model) {
}
