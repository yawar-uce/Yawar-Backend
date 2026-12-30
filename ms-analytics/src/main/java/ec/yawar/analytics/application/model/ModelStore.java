package ec.yawar.analytics.application.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelVersion;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Where the model versions and the forecast in force are kept. Every method throws
 * {@link ec.yawar.analytics.application.indicators.AnalyticsUnavailableException} when the database cannot answer now.
 */
public interface ModelStore {

    /** The version the forecasts use: the newest CURRENT one. */
    Optional<ModelVersion> current(Dataset dataset);

    /** The version a run created, if it got that far. */
    Optional<ModelVersion> ofRun(UUID runId);

    /** The highest version number of the dataset; 0 before the first. */
    int lastVersion(Dataset dataset);

    /** The versions of the dataset, the newest first: {@code limit} of them after skipping {@code offset}. */
    List<ModelVersion> versions(Dataset dataset, long offset, int limit);

    /** How many versions the dataset has. */
    long count(Dataset dataset);

    /** Writes a version; writing it again with another status is how its status changes. */
    void save(ModelVersion version);

    /** Marks REPLACED every older version that is still CURRENT. Doing it again changes nothing. */
    void retireBefore(ModelVersion current);

    /** Leaves this as the forecast in force of its dataset. */
    void saveForecast(CurrentForecast forecast);

    Optional<CurrentForecast> forecast(Dataset dataset);
}
