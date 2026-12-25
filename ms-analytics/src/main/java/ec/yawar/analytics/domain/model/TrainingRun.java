package ec.yawar.analytics.domain.model;

import ec.yawar.analytics.domain.indicators.Dataset;
import java.time.Instant;
import java.util.UUID;

/**
 * One training, from the request to its end.
 *
 * @param outcome      only when SUCCEEDED
 * @param modelVersion the version this run created, promoted or not; null while it runs, when FAILED and with NO_DATA
 * @param errorCode    only when FAILED
 */
public record TrainingRun(UUID id, Dataset dataset, Trigger trigger, Status status, Instant requestedAt,
        Instant startedAt, Instant finishedAt, Outcome outcome, Integer modelVersion, String errorCode) {

    /** The history could not be read or written. */
    public static final String DATABASE_UNAVAILABLE = "DATABASE_UNAVAILABLE";
    /** Anything else. */
    public static final String INTERNAL = "INTERNAL";

    /** Who asked for it. */
    public enum Trigger {
        /** The API. */
        MANUAL,
        /** The weekly one. */
        SCHEDULED
    }

    /** Where it is. */
    public enum Status {
        QUEUED, RUNNING, SUCCEEDED, FAILED;

        public boolean finished() {
            return false;
        }
    }

    /** How a run that succeeded ended. */
    public enum Outcome {
        /** The new version is the current one. */
        PROMOTED,
        /** The new version was not better: the current one stays. */
        KEPT_CURRENT,
        /** No series had four weeks of history: no version was created. */
        NO_DATA
    }

    public static TrainingRun queued(UUID id, Dataset dataset, Trigger trigger, Instant now) {
        return new TrainingRun(id, dataset, trigger, null, null, null, null, null, null, null);
    }

    /** It began; a run that had already begun (and was cut) keeps the moment it first did. */
    public TrainingRun started(Instant now) {
        return this;
    }

    public TrainingRun succeeded(Outcome how, Integer version, Instant now) {
        return this;
    }

    public TrainingRun failed(String code, Instant now) {
        return this;
    }
}
