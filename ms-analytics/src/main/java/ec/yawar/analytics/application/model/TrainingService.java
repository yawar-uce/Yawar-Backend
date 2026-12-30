package ec.yawar.analytics.application.model;

import ec.yawar.analytics.application.forecast.DemandHistory;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.forecast.DemandSeries;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.indicators.Period;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainedModel;
import ec.yawar.analytics.domain.model.Training;
import ec.yawar.analytics.domain.model.TrainingRun;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

/**
 * Runs one training. It is called for one run at a time (the queue of the trainings has a single active consumer),
 * and a run delivered again does no harm: a finished one is left alone, and one that was cut goes on from what it had
 * already written.
 */
@Service
public class TrainingService {

    private static final Logger log = LoggerFactory.getLogger(TrainingService.class);

    private final RunStore runs;
    private final ModelStore models;
    private final DemandHistory history;
    private final Announcer announcer;
    private final Clock clock;

    public TrainingService(RunStore runs, ModelStore models, DemandHistory history, Announcer announcer,
            Clock clock) {
        this.runs = runs;
        this.models = models;
        this.history = history;
        this.announcer = announcer;
        this.clock = clock;
    }

    /**
     * Trains the dataset of the run with the whole weeks there are, keeps the result as a new version, makes it the
     * current one only if it is better over the same weeks, leaves the forecast of today in force and keeps what
     * the other services have to be told. A failure ends the run as FAILED; it is never thrown.
     *
     * @return false only when not even the state of the run could be read or written: the same run must then be
     *         handed in again later
     */
    public boolean run(UUID runId) {
        TrainingRun run;
        try {
            run = runs.find(runId).orElse(null);
        } catch (AnalyticsUnavailableException e) {
            log.warn("Training run {} could not be read: the database is not available", runId);
            return false;
        }
        if (run == null || run.status().finished()) {
            return true;
        }
        try {
            run = run.started(clock.instant());
            runs.save(run);
            runs.save(train(run));
            return true;
        } catch (AnalyticsUnavailableException e) {
            log.warn("Training run {} failed: the database is not available", runId);
            return end(run.failed(TrainingRun.DATABASE_UNAVAILABLE, clock.instant()));
        } catch (RuntimeException e) {
            log.error("Training run {} failed", runId, e);
            return end(run.failed(TrainingRun.INTERNAL, clock.instant()));
        }
    }

    private TrainingRun train(TrainingRun run) {
        Dataset dataset = run.dataset();
        LocalDate thisWeek = Period.weekOf(Period.today(clock));
        LocalDate lastWeek = thisWeek.minusWeeks(1);
        List<DemandSeries> histories = DemandSeries.of(history.weekly(dataset, thisWeek), lastWeek);
        TrainedModel candidate = Training.train(histories, lastWeek);
        if (!candidate.hasData()) {
            return run.succeeded(TrainingRun.Outcome.NO_DATA, null, clock.instant());
        }
        Instant now = clock.instant();
        // A run that was cut after writing its version goes on with that one: it never makes two.
        ModelVersion made = models.ofRun(run.id()).orElse(null);
        Optional<ModelVersion> current = models.current(dataset).filter(version -> !version.runId().equals(run.id()));
        if (made == null) {
            boolean better = Training.improves(candidate, current.map(ModelVersion::model).orElse(null), histories);
            made = new ModelVersion(dataset, models.lastVersion(dataset) + 1,
                    better ? ModelStatus.CURRENT : ModelStatus.REJECTED, now, run.id(), candidate);
            models.save(made);
        }
        boolean promoted = made.status() != ModelStatus.REJECTED;
        ModelVersion inForce = promoted ? made : current.orElseThrow();
        if (promoted) {
            models.retireBefore(made);
        }
        TrainedModel today = promoted ? made.model() : Training.refit(inForce.model(), histories, lastWeek);
        CurrentForecast forecast = new CurrentForecast(dataset, inForce.version(), inForce.trainedAt(), now, today);
        models.saveForecast(forecast);
        // What the run has to say is kept before the run is written as ended: a run that ended has said it.
        announcer.announce(run, inForce, forecast);
        return run.succeeded(promoted ? TrainingRun.Outcome.PROMOTED : TrainingRun.Outcome.KEPT_CURRENT,
                made.version(), now);
    }

    /** The end of a run that failed is written if it can be: if not, the run stays RUNNING and can be delivered again. */
    private boolean end(TrainingRun failed) {
        try {
            runs.save(failed);
            return true;
        } catch (AnalyticsUnavailableException e) {
            log.warn("The failure of training run {} could not be written", failed.id());
            return false;
        }
    }
}
