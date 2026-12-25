package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.model.ModelStore;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;

/** The model versions, the forecast in force and the training runs, in ClickHouse and nowhere else. */
@Component
public class ClickHouseModelStore implements ModelStore, RunStore {

    @Override
    public Optional<ModelVersion> current(Dataset dataset) {
        return Optional.empty();
    }

    @Override
    public Optional<ModelVersion> ofRun(UUID runId) {
        return Optional.empty();
    }

    @Override
    public int lastVersion(Dataset dataset) {
        return 0;
    }

    @Override
    public void save(ModelVersion version) {
        // Nothing yet.
    }

    @Override
    public void retireBefore(ModelVersion current) {
        // Nothing yet.
    }

    @Override
    public void saveForecast(CurrentForecast forecast) {
        // Nothing yet.
    }

    @Override
    public Optional<CurrentForecast> forecast(Dataset dataset) {
        return Optional.empty();
    }

    @Override
    public void save(TrainingRun run) {
        // Nothing yet.
    }

    @Override
    public Optional<TrainingRun> find(UUID id) {
        return Optional.empty();
    }
}
