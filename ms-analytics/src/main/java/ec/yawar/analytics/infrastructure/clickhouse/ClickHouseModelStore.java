package ec.yawar.analytics.infrastructure.clickhouse;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.model.ModelStore;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainedModel;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Supplier;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * The model versions, the forecast in force and the training runs, in ClickHouse and nowhere else. A change of state
 * is a new row with a higher {@code revision}; every read is {@code FINAL}.
 */
@Component
public class ClickHouseModelStore implements ModelStore, RunStore {

    private static final String VERSION_COLUMNS = """
            SELECT dataset, version, status, toUnixTimestamp64Milli(trained_at) AS trained, run_id, model
            FROM model_versions FINAL
            """;

    private static final String RUN = """
            SELECT id, dataset, trigger, status, toUnixTimestamp64Milli(requested_at) AS requested,
                   toUnixTimestamp64Milli(started_at) AS started, toUnixTimestamp64Milli(finished_at) AS finished,
                   outcome, model_version, error_code
            FROM training_runs FINAL
            WHERE id = {id:String}
            """;

    private final ClickHouse clickHouse;
    private final ObjectMapper mapper;

    public ClickHouseModelStore(ClickHouse clickHouse, ObjectMapper mapper) {
        this.clickHouse = clickHouse;
        this.mapper = mapper;
    }

    @Override
    public Optional<ModelVersion> current(Dataset dataset) {
        return ask(() -> clickHouse.query(VERSION_COLUMNS
                + "WHERE dataset = {dataset:String} AND status = 'CURRENT' ORDER BY version DESC LIMIT 1",
                Map.of("dataset", dataset.name()))).stream().findFirst().map(this::version);
    }

    @Override
    public Optional<ModelVersion> ofRun(UUID runId) {
        return ask(() -> clickHouse.query(VERSION_COLUMNS + "WHERE run_id = {run:String} ORDER BY version LIMIT 1",
                Map.of("run", runId.toString()))).stream().findFirst().map(this::version);
    }

    @Override
    public int lastVersion(Dataset dataset) {
        return ask(() -> clickHouse.query(
                "SELECT max(version) AS last FROM model_versions FINAL WHERE dataset = {dataset:String}",
                Map.of("dataset", dataset.name()))).getFirst().get("last").asInt();
    }

    @Override
    public List<ModelVersion> versions(Dataset dataset, long offset, int limit) {
        return ask(() -> clickHouse.query(VERSION_COLUMNS
                + "WHERE dataset = {dataset:String} ORDER BY version DESC LIMIT {limit:UInt32} OFFSET {offset:UInt64}",
                Map.of("dataset", dataset.name(), "limit", String.valueOf(limit), "offset",
                        String.valueOf(offset)))).stream().map(this::version).toList();
    }

    @Override
    public long count(Dataset dataset) {
        return ask(() -> clickHouse.query(
                "SELECT count() AS versions FROM model_versions FINAL WHERE dataset = {dataset:String}",
                Map.of("dataset", dataset.name()))).getFirst().get("versions").asLong();
    }

    @Override
    public void save(ModelVersion version) {
        ObjectNode row = mapper.createObjectNode();
        row.put("dataset", version.dataset().name());
        row.put("version", version.version());
        row.put("status", version.status().name());
        row.put("revision", version.status() == ModelStatus.REPLACED ? 2 : 1);
        row.put("trained_at", millis(version.trainedAt()));
        row.put("run_id", version.runId().toString());
        row.put("model", mapper.writeValueAsString(version.model()));
        ask(() -> {
            clickHouse.insert("model_versions", List.of(row));
            return null;
        });
    }

    @Override
    public void retireBefore(ModelVersion current) {
        List<JsonNode> older = ask(() -> clickHouse.query(VERSION_COLUMNS
                + "WHERE dataset = {dataset:String} AND status = 'CURRENT' AND version < {version:UInt32}",
                Map.of("dataset", current.dataset().name(), "version", String.valueOf(current.version()))));
        for (JsonNode row : older) {
            save(version(row).replaced());
        }
    }

    @Override
    public void saveForecast(CurrentForecast forecast) {
        ObjectNode row = mapper.createObjectNode();
        row.put("dataset", forecast.dataset().name());
        row.put("model_version", forecast.modelVersion());
        row.put("trained_at", millis(forecast.trainedAt()));
        row.put("computed_at", millis(forecast.computedAt()));
        row.put("model", mapper.writeValueAsString(forecast.model()));
        ask(() -> {
            clickHouse.insert("forecasts", List.of(row));
            return null;
        });
    }

    @Override
    public Optional<CurrentForecast> forecast(Dataset dataset) {
        return ask(() -> clickHouse.query("""
                SELECT dataset, model_version, toUnixTimestamp64Milli(trained_at) AS trained,
                       toUnixTimestamp64Milli(computed_at) AS computed, model
                FROM forecasts FINAL
                WHERE dataset = {dataset:String}
                """, Map.of("dataset", dataset.name()))).stream().findFirst()
                .map(row -> new CurrentForecast(Dataset.valueOf(row.get("dataset").asString()),
                        row.get("model_version").asInt(), instant(row.get("trained")), instant(row.get("computed")),
                        mapper.readValue(row.get("model").asString(), TrainedModel.class)));
    }

    @Override
    public void save(TrainingRun run) {
        ObjectNode row = mapper.createObjectNode();
        row.put("id", run.id().toString());
        row.put("dataset", run.dataset().name());
        row.put("trigger", run.trigger().name());
        row.put("status", run.status().name());
        row.put("revision", switch (run.status()) {
            case QUEUED -> 1;
            case RUNNING -> 2;
            case SUCCEEDED, FAILED -> 3;
        });
        row.put("requested_at", millis(run.requestedAt()));
        row.put("started_at", run.startedAt() == null ? null : millis(run.startedAt()));
        row.put("finished_at", run.finishedAt() == null ? null : millis(run.finishedAt()));
        row.put("outcome", run.outcome() == null ? null : run.outcome().name());
        row.put("model_version", run.modelVersion());
        row.put("error_code", run.errorCode());
        ask(() -> {
            clickHouse.insert("training_runs", List.of(row));
            return null;
        });
    }

    @Override
    public Optional<TrainingRun> find(UUID id) {
        return ask(() -> clickHouse.query(RUN, Map.of("id", id.toString()))).stream().findFirst()
                .map(row -> new TrainingRun(UUID.fromString(row.get("id").asString()),
                        Dataset.valueOf(row.get("dataset").asString()),
                        TrainingRun.Trigger.valueOf(row.get("trigger").asString()),
                        TrainingRun.Status.valueOf(row.get("status").asString()),
                        instant(row.get("requested")), instant(row.get("started")), instant(row.get("finished")),
                        row.get("outcome").isNull() ? null
                                : TrainingRun.Outcome.valueOf(row.get("outcome").asString()),
                        row.get("model_version").isNull() ? null : row.get("model_version").asInt(),
                        row.get("error_code").isNull() ? null : row.get("error_code").asString()));
    }

    private ModelVersion version(JsonNode row) {
        return new ModelVersion(Dataset.valueOf(row.get("dataset").asString()), row.get("version").asInt(),
                ModelStatus.valueOf(row.get("status").asString()), instant(row.get("trained")),
                UUID.fromString(row.get("run_id").asString()),
                mapper.readValue(row.get("model").asString(), TrainedModel.class));
    }

    private static <T> T ask(Supplier<T> question) {
        try {
            return question.get();
        } catch (ClickHouseQueryException e) {
            throw new AnalyticsUnavailableException("ClickHouse cannot answer (code " + e.code() + ")", e);
        } catch (ClickHouseException e) {
            throw new AnalyticsUnavailableException("ClickHouse is not available", e);
        }
    }

    private static String millis(Instant instant) {
        return instant.truncatedTo(ChronoUnit.MILLIS).toString();
    }

    private static Instant instant(JsonNode millis) {
        return millis == null || millis.isNull() ? null : Instant.ofEpochMilli(millis.asLong());
    }
}
