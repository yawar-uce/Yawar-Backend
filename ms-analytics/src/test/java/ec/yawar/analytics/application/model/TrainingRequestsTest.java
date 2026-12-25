package ec.yawar.analytics.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.model.TrainingRun.Status;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class TrainingRequestsTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");

    private final InMemoryModels store = new InMemoryModels();
    /** What was put on the queue, and whether the run was already written when it was. */
    private final List<String> queued = new ArrayList<>();
    private RuntimeException failureOfTheQueue;
    private Instant now = NOW;

    private final TrainingQueue queue = run -> {
        if (failureOfTheQueue != null) {
            throw failureOfTheQueue;
        }
        queued.add(run.id() + (store.runs.containsKey(run.id()) ? " written" : " NOT WRITTEN"));
    };

    private final Clock clock = new Clock() {
        @Override
        public ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    private final TrainingRequests requests = new TrainingRequests(store, queue, clock);

    @Test
    void aRequestWritesTheRunQueuedAndThenPutsItOnTheQueue() {
        TrainingRun run = requests.request("key-0001", Dataset.DEMO);

        assertThat(run).isNotNull();
        assertThat(run).isEqualTo(TrainingRun.queued(run.id(), Dataset.DEMO, Trigger.MANUAL, NOW));
        assertThat(store.runs).containsOnlyKeys(run.id());
        assertThat(queued).containsExactly(run.id() + " written");
        assertThat(requests.find(run.id())).contains(run);
    }

    @Test
    void theSameKeyIsTheSameRunAndWhileItWaitsItIsQueuedAgain() {
        TrainingRun first = requests.request("key-0001", Dataset.DEMO);
        now = NOW.plusSeconds(30);

        TrainingRun again = requests.request("key-0001", Dataset.DEMO);

        assertThat(first).isNotNull();
        assertThat(again).isEqualTo(first);
        assertThat(store.runs).hasSize(1);
        assertThat(queued).as("in case the first time it did not get there").hasSize(2);
    }

    @Test
    void theSameKeyAfterTheRunBeganOrEndedOnlyAnswersWithIt() {
        TrainingRun first = requests.request("key-0001", Dataset.DEMO);
        assertThat(first).isNotNull();
        TrainingRun running = first.started(NOW.plusSeconds(1));
        store.save(running);
        assertThat(requests.request("key-0001", Dataset.DEMO)).isEqualTo(running);
        TrainingRun done = running.succeeded(Outcome.PROMOTED, 1, NOW.plusSeconds(9));
        store.save(done);

        assertThat(requests.request("key-0001", Dataset.DEMO)).isEqualTo(done);
        assertThat(queued).hasSize(1);
    }

    @Test
    void theSameKeyForAnotherDatasetIsRefused() {
        TrainingRun first = requests.request("key-0001", Dataset.DEMO);

        assertThatThrownBy(() -> requests.request("key-0001", Dataset.REAL))
                .isInstanceOf(IdempotencyKeyReusedException.class);
        assertThat(store.runs).hasSize(1);
        assertThat(store.find(first.id()).orElseThrow().dataset()).isEqualTo(Dataset.DEMO);
        assertThat(queued).hasSize(1);
    }

    @Test
    void anotherKeyIsAnotherRun() {
        TrainingRun one = requests.request("key-0001", Dataset.DEMO);
        TrainingRun other = requests.request("key-0002", Dataset.DEMO);

        assertThat(one).isNotNull();
        assertThat(other).isNotNull();
        assertThat(other.id()).isNotEqualTo(one.id());
        assertThat(store.runs).hasSize(2);
    }

    @Test
    void whenTheQueueDoesNotTakeItTheRequestFailsAndTheSameKeyTriesAgain() {
        failureOfTheQueue = new AnalyticsUnavailableException("broker down", null);

        assertThatThrownBy(() -> requests.request("key-0001", Dataset.REAL))
                .isInstanceOf(AnalyticsUnavailableException.class);
        assertThat(store.runs).hasSize(1);
        assertThat(store.runs.values()).extracting(TrainingRun::status).containsExactly(Status.QUEUED);

        failureOfTheQueue = null;
        TrainingRun run = requests.request("key-0001", Dataset.REAL);
        assertThat(store.runs).containsOnlyKeys(run.id());
        assertThat(queued).containsExactly(run.id() + " written");
    }

    @Test
    void theTrainingOfTheWeekIsOneRunHoweverManyTimesItIsAskedFor() {
        // Saturday 4 March 2090, then Sunday 23:59 in Guayaquil: the same week.
        TrainingRun first = requests.weekly(Dataset.REAL);
        now = Instant.parse("2090-03-06T04:59:59Z");
        TrainingRun again = requests.weekly(Dataset.REAL);

        assertThat(first).isNotNull();
        assertThat(first.trigger()).isEqualTo(Trigger.SCHEDULED);
        assertThat(first.status()).isEqualTo(Status.QUEUED);
        assertThat(first.requestedAt()).isEqualTo(NOW);
        assertThat(again).isEqualTo(first);
        assertThat(store.runs).hasSize(1);
    }

    @Test
    void aNewWeekOrAnotherDatasetIsAnotherRun() {
        TrainingRun thisWeek = requests.weekly(Dataset.REAL);
        TrainingRun demo = requests.weekly(Dataset.DEMO);
        // Midnight of Monday 6 March in Guayaquil.
        now = Instant.parse("2090-03-06T05:00:00Z");
        TrainingRun nextWeek = requests.weekly(Dataset.REAL);

        assertThat(thisWeek).isNotNull();
        assertThat(List.of(thisWeek.id(), demo.id(), nextWeek.id())).doesNotHaveDuplicates();
        assertThat(demo.dataset()).isEqualTo(Dataset.DEMO);
        assertThat(store.runs).hasSize(3);
        assertThat(queued).hasSize(3);
    }

    @Test
    void theWeeklyRunThatAlreadyEndedIsNotQueuedAgain() {
        TrainingRun first = requests.weekly(Dataset.REAL);
        assertThat(first).isNotNull();
        store.save(first.started(NOW).failed(TrainingRun.INTERNAL, NOW.plusSeconds(1)));

        TrainingRun again = requests.weekly(Dataset.REAL);

        assertThat(again.status()).isEqualTo(Status.FAILED);
        assertThat(queued).hasSize(1);
    }

    @Test
    void aRunNobodyAskedForIsNotFound() {
        assertThat(requests.find(java.util.UUID.randomUUID())).isEmpty();
        TrainingRun run = requests.request("key-0001", Dataset.DEMO);
        assertThat(run).isNotNull();
    }
}
