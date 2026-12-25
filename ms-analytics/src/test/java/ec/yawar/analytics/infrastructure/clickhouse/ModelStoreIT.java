package ec.yawar.analytics.infrastructure.clickhouse;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.AbstractAnalyticsIT;
import ec.yawar.analytics.application.model.ModelStore;
import ec.yawar.analytics.application.model.RunStore;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainedModel;
import ec.yawar.analytics.domain.model.Training;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/** The model versions, the forecast in force and the training runs in real ClickHouse. */
class ModelStoreIT extends AbstractAnalyticsIT {

    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");
    private static final UUID RUN_1 = UUID.fromString("00000000-0000-4000-8000-000000000001");
    private static final UUID RUN_2 = UUID.fromString("00000000-0000-4000-8000-000000000002");
    private static final UUID RUN_3 = UUID.fromString("00000000-0000-4000-8000-000000000003");

    @Autowired ModelStore models;
    @Autowired RunStore runs;

    @BeforeEach
    void nothingYet() {
        for (String table : List.of("model_versions", "forecasts", "training_runs")) {
            clickHouse.execute("TRUNCATE TABLE " + table, Map.of());
        }
    }

    /** A real trained model: Holt for a growing series, the moving average for the rest, nulls where nothing is known. */
    private static TrainedModel model(int weeks) {
        List<WeeklyDemand> rows = new ArrayList<>();
        for (int week = 0; week < weeks; week++) {
            rows.add(new WeeklyDemand(LAST_WEEK.minusWeeks(weeks - 1L - week), "O_POS", "RBC", 3L * week + 5));
        }
        return Training.train(DemandSeries.of(rows, LAST_WEEK), LAST_WEEK);
    }

    private static ModelVersion version(Dataset dataset, int number, ModelStatus status, UUID run) {
        return new ModelVersion(dataset, number, status, NOW.plusSeconds(number), run, model(20));
    }

    @Test
    void theTablesCameWithTheThirdMigration() {
        assertThat(clickHouse.query("SELECT version, name FROM schema_migrations FINAL ORDER BY version", Map.of()))
                .extracting(row -> row.path("version").asInt() + " " + row.path("name").asString())
                .contains("3 models");
        assertThat(clickHouse.query("""
                SELECT name FROM system.tables WHERE database = {db:String}
                  AND name IN ('model_versions', 'forecasts', 'training_runs') ORDER BY name
                """, Map.of("db", DATABASE))).extracting(row -> row.path("name").asString())
                .containsExactly("forecasts", "model_versions", "training_runs");
    }

    @Test
    void aVersionComesBackExactlyAsItWasWritten() {
        ModelVersion written = version(Dataset.DEMO, 1, ModelStatus.CURRENT, RUN_1);

        models.save(written);

        assertThat(models.current(Dataset.DEMO)).contains(written);
        assertThat(models.ofRun(RUN_1)).contains(written);
        assertThat(written.model().series()).hasSize(32);
        assertThat(written.model().series("AB_NEG", "PLASMA").forecast().accuracy().wape()).as("a null stays null")
                .isNull();
    }

    @Test
    void beforeTheFirstVersionThereIsNothingAndTheLastNumberIsZero() {
        assertThat(models.current(Dataset.REAL)).isEmpty();
        assertThat(models.ofRun(RUN_1)).isEmpty();
        assertThat(models.lastVersion(Dataset.REAL)).isZero();
        assertThat(models.forecast(Dataset.REAL)).isEmpty();
        models.save(version(Dataset.REAL, 1, ModelStatus.CURRENT, RUN_1));
        assertThat(models.lastVersion(Dataset.REAL)).as("and then it counts").isEqualTo(1);
    }

    @Test
    void theCurrentModelIsTheNewestCurrentOfItsDataset() {
        models.save(version(Dataset.REAL, 1, ModelStatus.CURRENT, RUN_1));
        models.save(version(Dataset.REAL, 2, ModelStatus.REJECTED, RUN_2));
        models.save(version(Dataset.DEMO, 1, ModelStatus.CURRENT, RUN_3));

        assertThat(models.current(Dataset.REAL)).map(ModelVersion::version).contains(1);
        assertThat(models.current(Dataset.REAL)).map(ModelVersion::runId).contains(RUN_1);
        assertThat(models.lastVersion(Dataset.REAL)).isEqualTo(2);
        assertThat(models.lastVersion(Dataset.DEMO)).isEqualTo(1);
        assertThat(models.ofRun(RUN_2)).map(ModelVersion::status).contains(ModelStatus.REJECTED);
    }

    @Test
    void aNewCurrentVersionRetiresTheOlderOnesAndOnlyThose() {
        models.save(version(Dataset.REAL, 1, ModelStatus.CURRENT, RUN_1));
        models.save(version(Dataset.DEMO, 1, ModelStatus.CURRENT, RUN_3));
        ModelVersion second = version(Dataset.REAL, 2, ModelStatus.CURRENT, RUN_2);
        models.save(second);

        models.retireBefore(second);
        models.retireBefore(second);

        assertThat(models.ofRun(RUN_1)).map(ModelVersion::status).contains(ModelStatus.REPLACED);
        assertThat(models.current(Dataset.REAL)).contains(second);
        assertThat(models.current(Dataset.DEMO)).map(ModelVersion::runId).contains(RUN_3);
        assertThat(clickHouse.query("SELECT count() AS n FROM model_versions FINAL", Map.of()).getFirst()
                .path("n").asLong()).isEqualTo(3);
    }

    @Test
    void theVersionsOfADatasetComeTheNewestFirstInPagesAndEachCountsOnce() {
        models.save(version(Dataset.DEMO, 1, ModelStatus.CURRENT, RUN_1));
        models.save(version(Dataset.DEMO, 2, ModelStatus.REJECTED, RUN_2));
        ModelVersion third = version(Dataset.DEMO, 3, ModelStatus.CURRENT, RUN_3);
        models.save(third);
        models.retireBefore(third);
        models.save(version(Dataset.REAL, 1, ModelStatus.CURRENT, RUN_1));

        assertThat(models.count(Dataset.DEMO)).as("the replaced one is one version, not two").isEqualTo(3);
        assertThat(models.count(Dataset.REAL)).isEqualTo(1);
        assertThat(models.versions(Dataset.DEMO, 0, 50)).extracting(v -> v.version() + " " + v.status())
                .containsExactly("3 CURRENT", "2 REJECTED", "1 REPLACED");
        assertThat(models.versions(Dataset.DEMO, 0, 2)).extracting(ModelVersion::version).containsExactly(3, 2);
        assertThat(models.versions(Dataset.DEMO, 2, 2)).extracting(ModelVersion::version).containsExactly(1);
        assertThat(models.versions(Dataset.DEMO, 4, 2)).isEmpty();
        assertThat(models.versions(Dataset.DEMO, 0, 1)).containsExactly(third);
        assertThat(models.versions(Dataset.REAL, 0, 50)).extracting(ModelVersion::dataset)
                .containsExactly(Dataset.REAL);
    }

    @Test
    void aReplacedVersionNeverComesBackAsCurrent() {
        ModelVersion first = version(Dataset.REAL, 1, ModelStatus.CURRENT, RUN_1);
        models.save(first.replaced());
        // The older state, written late.
        models.save(first);

        assertThat(models.ofRun(RUN_1)).map(ModelVersion::status).contains(ModelStatus.REPLACED);
        assertThat(models.current(Dataset.REAL)).isEmpty();
    }

    @Test
    void theForecastInForceIsTheLastOneComputedOfEachDataset() {
        CurrentForecast first = new CurrentForecast(Dataset.REAL, 1, NOW, NOW, model(20));
        CurrentForecast later = new CurrentForecast(Dataset.REAL, 1, NOW, NOW.plusSeconds(3600), model(21));
        CurrentForecast demo = new CurrentForecast(Dataset.DEMO, 4, NOW.minusSeconds(60), NOW, model(12));

        models.saveForecast(first);
        assertThat(models.forecast(Dataset.REAL)).contains(first);
        models.saveForecast(later);
        models.saveForecast(demo);

        assertThat(models.forecast(Dataset.REAL)).contains(later);
        assertThat(models.forecast(Dataset.DEMO)).contains(demo);
    }

    @Test
    void aRunComesBackAsItIsInEachOfItsStates() {
        Instant requested = Instant.parse("2090-03-04T14:59:55.123Z");
        TrainingRun queued = TrainingRun.queued(RUN_1, Dataset.DEMO, Trigger.SCHEDULED, requested);

        assertThat(runs.find(RUN_1)).isEmpty();
        runs.save(queued);
        assertThat(runs.find(RUN_1)).contains(queued);

        TrainingRun running = queued.started(NOW);
        runs.save(running);
        assertThat(runs.find(RUN_1)).contains(running);

        TrainingRun done = running.succeeded(Outcome.KEPT_CURRENT, 4, NOW.plusSeconds(11));
        runs.save(done);
        assertThat(runs.find(RUN_1)).contains(done);
        assertThat(done.modelVersion()).isEqualTo(4);
    }

    @Test
    void aFailedRunKeepsItsCodeAndARunNeverGoesBack() {
        TrainingRun queued = TrainingRun.queued(RUN_2, Dataset.REAL, Trigger.MANUAL, NOW);
        TrainingRun failed = queued.started(NOW.plusSeconds(1)).failed(TrainingRun.DATABASE_UNAVAILABLE,
                NOW.plusSeconds(2));
        runs.save(failed);
        // Older states written late do not win.
        runs.save(queued.started(NOW.plusSeconds(1)));
        runs.save(queued);

        assertThat(runs.find(RUN_2)).contains(failed);
        assertThat(failed.errorCode()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(runs.find(RUN_1)).as("another run").isEmpty();
    }
}
