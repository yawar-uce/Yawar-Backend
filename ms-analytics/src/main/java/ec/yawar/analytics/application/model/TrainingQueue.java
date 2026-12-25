package ec.yawar.analytics.application.model;

import ec.yawar.analytics.domain.model.TrainingRun;

/** The queue of the trainings: whatever the number of replicas, one run is taken from it at a time. */
public interface TrainingQueue {

    /**
     * Asks for that run to be trained. Asking twice does no harm: a run that already ended is left alone.
     *
     * @throws ec.yawar.analytics.application.indicators.AnalyticsUnavailableException the queue did not take it
     */
    void ask(TrainingRun run);
}
