package ec.yawar.analytics.application.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** The stores of the models and the runs, in memory, for the tests of the services. */
public class InMemoryModels implements ModelStore, RunStore {

    public final Map<String, ModelVersion> versions = new LinkedHashMap<>();
    public final Map<Dataset, CurrentForecast> forecasts = new LinkedHashMap<>();
    public final Map<UUID, TrainingRun> runs = new LinkedHashMap<>();
    /** Every state a run was written with, in order. */
    public final List<TrainingRun> written = new ArrayList<>();
    /** When set, every call fails with it. */
    public RuntimeException failure;
    /** When set, writing a forecast fails with it once. */
    public RuntimeException failureOfTheForecast;

    private void check() {
        if (failure != null) {
            throw failure;
        }
    }

    public List<ModelVersion> of(Dataset dataset) {
        return versions.values().stream().filter(version -> version.dataset() == dataset)
                .sorted(Comparator.comparingInt(ModelVersion::version)).toList();
    }

    @Override
    public Optional<ModelVersion> current(Dataset dataset) {
        check();
        return of(dataset).stream().filter(version -> version.status() == ModelStatus.CURRENT)
                .max(Comparator.comparingInt(ModelVersion::version));
    }

    @Override
    public Optional<ModelVersion> ofRun(UUID runId) {
        check();
        return versions.values().stream().filter(version -> version.runId().equals(runId)).findFirst();
    }

    @Override
    public int lastVersion(Dataset dataset) {
        check();
        return of(dataset).stream().mapToInt(ModelVersion::version).max().orElse(0);
    }

    @Override
    public List<ModelVersion> versions(Dataset dataset, long offset, int limit) {
        check();
        return of(dataset).reversed().stream().skip(offset).limit(limit).toList();
    }

    @Override
    public long count(Dataset dataset) {
        check();
        return of(dataset).size();
    }

    @Override
    public void save(ModelVersion version) {
        check();
        versions.put(version.dataset() + ":" + version.version(), version);
    }

    @Override
    public void retireBefore(ModelVersion current) {
        check();
        for (ModelVersion version : of(current.dataset())) {
            if (version.status() == ModelStatus.CURRENT && version.version() < current.version()) {
                save(version.replaced());
            }
        }
    }

    @Override
    public void saveForecast(CurrentForecast forecast) {
        check();
        if (failureOfTheForecast != null) {
            RuntimeException once = failureOfTheForecast;
            failureOfTheForecast = null;
            throw once;
        }
        forecasts.put(forecast.dataset(), forecast);
    }

    @Override
    public Optional<CurrentForecast> forecast(Dataset dataset) {
        check();
        return Optional.ofNullable(forecasts.get(dataset));
    }

    @Override
    public void save(TrainingRun run) {
        check();
        runs.put(run.id(), run);
        written.add(run);
    }

    @Override
    public Optional<TrainingRun> find(UUID id) {
        check();
        return Optional.ofNullable(runs.get(id));
    }
}
