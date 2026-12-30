package ec.yawar.analytics.domain.model;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.model.TrainingRun.Status;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class TrainingRunTest {

    private static final UUID ID = UUID.fromString("4c5d6e7f-8a9b-4c0d-9e1f-2a3b4c5d6e7f");
    private static final Instant T0 = Instant.parse("2090-03-04T15:00:00Z");

    private final TrainingRun queued = TrainingRun.queued(ID, Dataset.DEMO, Trigger.MANUAL, T0);

    @Test
    void aRunStartsQueuedWithNothingElseKnown() {
        assertThat(queued).isEqualTo(new TrainingRun(ID, Dataset.DEMO, Trigger.MANUAL, Status.QUEUED, T0, null, null,
                null, null, null));
        assertThat(queued.status().finished()).isFalse();
    }

    @Test
    void itRunsFromTheMomentItFirstStarted() {
        TrainingRun running = queued.started(T0.plusSeconds(1));

        assertThat(running.status()).isEqualTo(Status.RUNNING);
        assertThat(running.startedAt()).isEqualTo(T0.plusSeconds(1));
        assertThat(running.requestedAt()).isEqualTo(T0);
        assertThat(running.status().finished()).isFalse();
        assertThat(running.started(T0.plusSeconds(50)).startedAt()).as("cut and delivered again")
                .isEqualTo(T0.plusSeconds(1));
    }

    @Test
    void itSucceedsWithItsOutcomeAndTheVersionItCreated() {
        TrainingRun done = queued.started(T0.plusSeconds(1)).succeeded(Outcome.KEPT_CURRENT, 4, T0.plusSeconds(12));

        assertThat(done).isEqualTo(new TrainingRun(ID, Dataset.DEMO, Trigger.MANUAL, Status.SUCCEEDED, T0,
                T0.plusSeconds(1), T0.plusSeconds(12), Outcome.KEPT_CURRENT, 4, null));
        assertThat(done.status().finished()).isTrue();
    }

    @Test
    void withoutDataItSucceedsWithoutVersion() {
        TrainingRun done = queued.started(T0).succeeded(Outcome.NO_DATA, 9, T0.plusSeconds(2));

        assertThat(done.outcome()).isEqualTo(Outcome.NO_DATA);
        assertThat(done.modelVersion()).isNull();
    }

    @Test
    void itFailsWithACodeAndNothingElse() {
        TrainingRun failed = queued.started(T0.plusSeconds(1)).failed(TrainingRun.DATABASE_UNAVAILABLE,
                T0.plusSeconds(3));

        assertThat(failed).isEqualTo(new TrainingRun(ID, Dataset.DEMO, Trigger.MANUAL, Status.FAILED, T0,
                T0.plusSeconds(1), T0.plusSeconds(3), null, null, "DATABASE_UNAVAILABLE"));
        assertThat(failed.status().finished()).isTrue();
    }
}
