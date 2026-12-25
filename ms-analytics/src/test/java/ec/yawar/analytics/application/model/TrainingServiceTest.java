package ec.yawar.analytics.application.model;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

import ec.yawar.analytics.application.forecast.DemandHistory;
import ec.yawar.analytics.application.indicators.AnalyticsUnavailableException;
import ec.yawar.analytics.application.indicators.IndicatorsReader;
import ec.yawar.analytics.application.publication.InMemoryPublications;
import ec.yawar.analytics.domain.forecast.ForecastMethod;
import ec.yawar.analytics.domain.forecast.WeeklyDemand;
import ec.yawar.analytics.domain.indicators.Dataset;
import ec.yawar.analytics.domain.model.CurrentForecast;
import ec.yawar.analytics.domain.model.ModelStatus;
import ec.yawar.analytics.domain.model.ModelVersion;
import ec.yawar.analytics.domain.model.TrainingRun;
import ec.yawar.analytics.domain.model.TrainingRun.Outcome;
import ec.yawar.analytics.domain.model.TrainingRun.Status;
import ec.yawar.analytics.domain.model.TrainingRun.Trigger;
import ec.yawar.analytics.domain.publication.Publication;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Now is Saturday 4 March 2090: the last whole week starts on Monday 20 February. */
class TrainingServiceTest {

    private static final Instant NOW = Instant.parse("2090-03-04T15:00:00Z");
    private static final LocalDate THIS_WEEK = LocalDate.parse("2090-02-27");
    private static final LocalDate LAST_WEEK = LocalDate.parse("2090-02-20");

    private final InMemoryModels store = new InMemoryModels();
    private final List<String> asked = new ArrayList<>();
    private Instant now = NOW;
    /** Weeks of history there are: O positive red cells grow three units a week. */
    private int weeks = 20;
    private RuntimeException failureOfTheHistory;
    /** When set, the stores stop answering from the moment the history is asked for. */
    private RuntimeException failureOfTheStoresFromThen;

    private final DemandHistory history = (dataset, before) -> {
        asked.add(dataset + " before " + before);
        if (failureOfTheStoresFromThen != null) {
            store.failure = failureOfTheStoresFromThen;
        }
        if (failureOfTheHistory != null) {
            throw failureOfTheHistory;
        }
        List<WeeklyDemand> rows = new ArrayList<>();
        for (int week = 0; week < weeks; week++) {
            rows.add(new WeeklyDemand(before.minusWeeks(weeks - (long) week), "O_POS", "RBC", 3L * week + 5));
        }
        return rows;
    };

    private final Clock clock = new Clock() {
        @Override
        public java.time.ZoneId getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    };

    private final InMemoryPublications publications = new InMemoryPublications();
    private final IndicatorsReader reader = mock(IndicatorsReader.class);
    private boolean publishDemoShortages;
    private final Announcer announcer = new Announcer(reader, publications, () -> publishDemoShortages, clock);
    private final TrainingService service = new TrainingService(store, store, history, announcer, clock);

    private UUID queued(Dataset dataset) {
        UUID id = UUID.randomUUID();
        store.save(TrainingRun.queued(id, dataset, Trigger.MANUAL, now.minusSeconds(5)));
        return id;
    }

    private TrainingRun run(UUID id) {
        return store.find(id).orElseThrow();
    }

    @Test
    void theFirstTrainingMakesVersionOneTheCurrentModel() {
        UUID id = queued(Dataset.REAL);

        service.run(id);

        assertThat(asked).containsExactly("REAL before " + THIS_WEEK);
        assertThat(store.of(Dataset.REAL)).hasSize(1);
        ModelVersion version = store.of(Dataset.REAL).getFirst();
        assertThat(version.version()).isEqualTo(1);
        assertThat(version.status()).isEqualTo(ModelStatus.CURRENT);
        assertThat(version.trainedAt()).isEqualTo(NOW);
        assertThat(version.runId()).isEqualTo(id);
        assertThat(version.model().lastWeek()).isEqualTo(LAST_WEEK);
        assertThat(version.model().series("O_POS", "RBC").forecast().method()).isEqualTo(ForecastMethod.HOLT);
        assertThat(run(id)).isEqualTo(new TrainingRun(id, Dataset.REAL, Trigger.MANUAL, Status.SUCCEEDED,
                NOW.minusSeconds(5), NOW, NOW, Outcome.PROMOTED, 1, null));
    }

    @Test
    void theRunIsSeenRunningBeforeItEnds() {
        UUID id = queued(Dataset.REAL);

        service.run(id);

        assertThat(store.written).extracting(TrainingRun::status)
                .containsExactly(Status.QUEUED, Status.RUNNING, Status.SUCCEEDED);
    }

    @Test
    void theForecastInForceIsThatOfTheNewCurrentModel() {
        UUID id = queued(Dataset.REAL);

        service.run(id);

        assertThat(store.forecasts).containsOnlyKeys(Dataset.REAL);
        CurrentForecast forecast = store.forecasts.get(Dataset.REAL);
        assertThat(forecast.modelVersion()).isEqualTo(1);
        assertThat(forecast.trainedAt()).isEqualTo(NOW);
        assertThat(forecast.computedAt()).isEqualTo(NOW);
        assertThat(forecast.model()).isEqualTo(store.of(Dataset.REAL).getFirst().model());
    }

    @Test
    void trainingAgainWithTheSameHistoryKeepsTheCurrentModel() {
        service.run(queued(Dataset.REAL));
        now = NOW.plusSeconds(3600);
        UUID second = queued(Dataset.REAL);

        service.run(second);

        assertThat(store.of(Dataset.REAL)).extracting(ModelVersion::status)
                .containsExactly(ModelStatus.CURRENT, ModelStatus.REJECTED);
        assertThat(run(second).outcome()).isEqualTo(Outcome.KEPT_CURRENT);
        assertThat(run(second).modelVersion()).as("the version it created, though rejected").isEqualTo(2);
        CurrentForecast forecast = store.forecasts.get(Dataset.REAL);
        assertThat(forecast.modelVersion()).isEqualTo(1);
        assertThat(forecast.trainedAt()).isEqualTo(NOW);
        assertThat(forecast.computedAt()).isEqualTo(NOW.plusSeconds(3600));
    }

    @Test
    void whenTheCurrentModelStaysItsMethodsGiveTheForecastOfTheNewWeek() {
        service.run(queued(Dataset.REAL));
        // A week later there is one more week of the same pattern.
        now = NOW.plusSeconds(7 * 86400);
        weeks = 21;
        UUID second = queued(Dataset.REAL);

        service.run(second);

        assertThat(run(second).outcome()).isEqualTo(Outcome.KEPT_CURRENT);
        CurrentForecast forecast = store.forecasts.get(Dataset.REAL);
        assertThat(forecast.modelVersion()).isEqualTo(1);
        assertThat(forecast.model().lastWeek()).isEqualTo(THIS_WEEK);
        assertThat(forecast.model().series("O_POS", "RBC").forecast().weeksUsed()).isEqualTo(21);
        assertThat(forecast.model().series("O_POS", "RBC").forecast().method()).isEqualTo(ForecastMethod.HOLT);
    }

    @Test
    void aBetterModelReplacesTheCurrentOne() {
        // With eleven weeks only the moving average is possible.
        weeks = 11;
        service.run(queued(Dataset.REAL));
        assertThat(store.of(Dataset.REAL)).hasSize(1);
        assertThat(store.of(Dataset.REAL).getFirst().model().series("O_POS", "RBC").forecast().method())
                .isEqualTo(ForecastMethod.MOVING_AVERAGE);
        // Nine weeks later Holt can be tried, and it follows the growth better over the same weeks.
        now = NOW.plusSeconds(9 * 7 * 86400);
        weeks = 20;
        UUID second = queued(Dataset.REAL);

        service.run(second);

        assertThat(store.of(Dataset.REAL)).extracting(ModelVersion::status)
                .containsExactly(ModelStatus.REPLACED, ModelStatus.CURRENT);
        assertThat(run(second).outcome()).isEqualTo(Outcome.PROMOTED);
        assertThat(run(second).modelVersion()).isEqualTo(2);
        assertThat(store.forecasts.get(Dataset.REAL).modelVersion()).isEqualTo(2);
        assertThat(store.forecasts.get(Dataset.REAL).model().series("O_POS", "RBC").forecast().method())
                .isEqualTo(ForecastMethod.HOLT);
    }

    @Test
    void eachDatasetHasItsOwnVersions() {
        service.run(queued(Dataset.REAL));
        UUID demo = queued(Dataset.DEMO);

        service.run(demo);

        assertThat(asked).containsExactly("REAL before " + THIS_WEEK, "DEMO before " + THIS_WEEK);
        assertThat(store.of(Dataset.DEMO)).extracting(ModelVersion::version).containsExactly(1);
        assertThat(store.of(Dataset.DEMO).getFirst().status()).isEqualTo(ModelStatus.CURRENT);
        assertThat(run(demo).outcome()).isEqualTo(Outcome.PROMOTED);
        assertThat(store.forecasts).containsOnlyKeys(Dataset.REAL, Dataset.DEMO);
    }

    @Test
    void withoutFourWeeksOfHistoryTheRunSucceedsAndThereIsNoVersion() {
        weeks = 3;
        UUID id = queued(Dataset.REAL);

        service.run(id);

        assertThat(run(id).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(run(id).outcome()).isEqualTo(Outcome.NO_DATA);
        assertThat(run(id).modelVersion()).isNull();
        assertThat(store.versions).isEmpty();
        assertThat(store.forecasts).isEmpty();
    }

    @Test
    void whenTheHistoryCannotBeReadTheRunFailsAndSaysWhy() {
        failureOfTheHistory = new AnalyticsUnavailableException("down", null);
        UUID id = queued(Dataset.REAL);

        assertThatCode(() -> service.run(id)).doesNotThrowAnyException();

        assertThat(run(id).status()).isEqualTo(Status.FAILED);
        assertThat(run(id).errorCode()).isEqualTo("DATABASE_UNAVAILABLE");
        assertThat(run(id).finishedAt()).isEqualTo(NOW);
        assertThat(store.versions).isEmpty();
    }

    @Test
    void anyOtherFailureEndsTheRunAsInternal() {
        failureOfTheHistory = new IllegalStateException("unexpected");
        UUID id = queued(Dataset.REAL);

        assertThatCode(() -> service.run(id)).doesNotThrowAnyException();

        assertThat(run(id).status()).isEqualTo(Status.FAILED);
        assertThat(run(id).errorCode()).isEqualTo("INTERNAL");
    }

    @Test
    void aRunThatAlreadyEndedIsLeftAlone() {
        UUID id = queued(Dataset.REAL);
        service.run(id);
        TrainingRun ended = run(id);
        now = NOW.plusSeconds(60);

        service.run(id);

        assertThat(ended.status()).isEqualTo(Status.SUCCEEDED);
        assertThat(run(id)).isEqualTo(ended);
        assertThat(store.of(Dataset.REAL)).hasSize(1);
        assertThat(asked).hasSize(1);
    }

    @Test
    void aRunNobodyKnowsDoesNothing() {
        assertThatCode(() -> service.run(UUID.randomUUID())).doesNotThrowAnyException();

        assertThat(asked).isEmpty();
        assertThat(store.versions).isEmpty();
        assertThat(store.runs).isEmpty();
        UUID known = queued(Dataset.REAL);
        service.run(known);
        assertThat(run(known).status()).as("and a known one does run").isEqualTo(Status.SUCCEEDED);
    }

    @Test
    void aRunCutAfterWritingItsVersionGoesOnWithThatVersionAndNeverMakesTwo() {
        service.run(queued(Dataset.REAL));
        now = NOW.plusSeconds(3600);
        UUID second = queued(Dataset.REAL);
        // The database goes away just when the forecast is written: the version of the run is already there.
        store.failureOfTheForecast = new AnalyticsUnavailableException("down", null);
        service.run(second);
        assertThat(run(second).status()).isEqualTo(Status.FAILED);
        assertThat(store.of(Dataset.REAL)).hasSize(2);
        // The message of the run is delivered again while it was still RUNNING (the failure could not be written).
        store.runs.put(second, TrainingRun.queued(second, Dataset.REAL, Trigger.MANUAL, NOW).started(now));
        now = NOW.plusSeconds(7200);

        service.run(second);

        assertThat(store.of(Dataset.REAL)).extracting(ModelVersion::status)
                .containsExactly(ModelStatus.CURRENT, ModelStatus.REJECTED);
        assertThat(run(second).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(run(second).outcome()).isEqualTo(Outcome.KEPT_CURRENT);
        assertThat(run(second).modelVersion()).isEqualTo(2);
        assertThat(run(second).startedAt()).isEqualTo(NOW.plusSeconds(3600));
        assertThat(store.forecasts.get(Dataset.REAL).modelVersion()).isEqualTo(1);
    }

    @Test
    void aPromotionCutHalfwayEndsWithOneCurrentVersion() {
        weeks = 11;
        service.run(queued(Dataset.REAL));
        now = NOW.plusSeconds(9 * 7 * 86400);
        weeks = 20;
        UUID second = queued(Dataset.REAL);
        store.failureOfTheForecast = new AnalyticsUnavailableException("down", null);
        service.run(second);
        assertThat(run(second).status()).isEqualTo(Status.FAILED);
        store.runs.put(second, TrainingRun.queued(second, Dataset.REAL, Trigger.MANUAL, NOW).started(now));

        service.run(second);

        assertThat(store.of(Dataset.REAL)).extracting(ModelVersion::status)
                .containsExactly(ModelStatus.REPLACED, ModelStatus.CURRENT);
        assertThat(run(second).outcome()).isEqualTo(Outcome.PROMOTED);
        assertThat(store.forecasts.get(Dataset.REAL).modelVersion()).isEqualTo(2);
    }

    @Test
    void aRunThatEndsHasAlreadyKeptWhatItHasToSay() {
        List<String> stateOfTheRunWhenItWasKept = new ArrayList<>();
        InMemoryPublications watched = new InMemoryPublications() {
            @Override
            public synchronized boolean add(Publication publication) {
                stateOfTheRunWhenItWasKept.add(publication.eventType() + " while "
                        + store.find(UUID.fromString(publication.correlationId())).orElseThrow().status());
                return super.add(publication);
            }
        };
        TrainingService watchedService = new TrainingService(store, store, history,
                new Announcer(reader, watched, () -> false, clock), clock);
        UUID id = queued(Dataset.DEMO);

        assertThat(watchedService.run(id)).isTrue();

        assertThat(run(id).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(stateOfTheRunWhenItWasKept).containsExactly("analytics.forecast.updated while RUNNING");
        assertThat(watched.kept.values()).hasSize(1);
        Publication said = watched.kept.values().iterator().next();
        assertThat(said.aggregateId()).isEqualTo("DEMO");
        assertThat(said.aggregateVersion()).isEqualTo(1);
        assertThat(said.correlationId()).isEqualTo(id.toString());
        assertThat(said.occurredAt()).isEqualTo(NOW);
    }

    @Test
    void theShortagesOfTheRealDatasetAreKeptWithTheRunAndNothingIsSaidWithoutData() {
        when(reader.availableUnits(Dataset.REAL, Instant.parse("2090-03-06T05:00:00Z"))).thenReturn(List.of());
        UUID id = queued(Dataset.REAL);

        service.run(id);

        assertThat(publications.kept.values()).extracting(one -> one.eventType() + " " + one.aggregateId())
                .containsExactly("analytics.forecast.updated REAL",
                        "analytics.shortage.predicted REAL:O_POS:RBC:2090-03-06");
        assertThat(publications.kept.values()).extracting(Publication::correlationId).containsOnly(id.toString());

        publications.kept.clear();
        weeks = 2;
        UUID withoutData = queued(Dataset.REAL);
        service.run(withoutData);
        assertThat(run(withoutData).outcome()).isEqualTo(Outcome.NO_DATA);
        assertThat(publications.kept).isEmpty();
    }

    @Test
    void aTrainingThatKeepsTheCurrentModelSaysNoNewVersion() {
        when(reader.availableUnits(any(), any())).thenReturn(List.of());
        service.run(queued(Dataset.REAL));
        assertThat(publications.kept.values()).hasSize(2);
        UUID second = queued(Dataset.REAL);

        service.run(second);

        assertThat(run(second).outcome()).isEqualTo(Outcome.KEPT_CURRENT);
        assertThat(store.of(Dataset.REAL)).hasSize(2);
        assertThat(publications.kept.values()).as("the rejected version is not announced").hasSize(2);
        assertThat(publications.kept.values()).extracting(Publication::aggregateVersion).containsOnly(1);
    }

    @Test
    void whenWhatItHasToSayCannotBeKeptTheRunFailsAndSaysWhy() {
        publications.failure = new AnalyticsUnavailableException("down", null);
        UUID id = queued(Dataset.DEMO);

        assertThat(service.run(id)).isTrue();

        assertThat(run(id).status()).isEqualTo(Status.FAILED);
        assertThat(run(id).errorCode()).isEqualTo(TrainingRun.DATABASE_UNAVAILABLE);
        publications.failure = null;
        UUID next = queued(Dataset.DEMO);
        service.run(next);
        assertThat(run(next).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(publications.kept.values()).as("the next training says which version is the current one")
                .extracting(one -> one.eventType() + " " + one.aggregateId() + " v" + one.aggregateVersion())
                .containsExactly("analytics.forecast.updated DEMO v1");
    }

    @Test
    void aRunThatEndedWellOrBadlyOrThatNobodyKnowsIsDoneWith() {
        UUID id = queued(Dataset.REAL);

        assertThat(service.run(id)).isTrue();
        assertThat(run(id).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(service.run(id)).as("already ended").isTrue();
        assertThat(service.run(UUID.randomUUID())).as("nobody knows it").isTrue();
        failureOfTheHistory = new IllegalStateException("unexpected");
        UUID failing = queued(Dataset.REAL);
        assertThat(service.run(failing)).as("its failure was written").isTrue();
        assertThat(run(failing).status()).isEqualTo(Status.FAILED);
    }

    @Test
    void whenTheRunCannotEvenBeReadItMustBeHandedInAgain() {
        UUID id = queued(Dataset.REAL);
        store.failure = new AnalyticsUnavailableException("down", null);

        assertThat(service.run(id)).isFalse();
    }

    @Test
    void whenItsFailureCannotBeWrittenItMustBeHandedInAgainAndThenItGoesOn() {
        UUID id = queued(Dataset.REAL);
        failureOfTheStoresFromThen = new AnalyticsUnavailableException("down", null);

        assertThat(service.run(id)).isFalse();

        failureOfTheStoresFromThen = null;
        store.failure = null;
        assertThat(run(id).status()).as("it was left running").isEqualTo(Status.RUNNING);
        assertThat(service.run(id)).isTrue();
        assertThat(run(id).status()).isEqualTo(Status.SUCCEEDED);
        assertThat(run(id).outcome()).isEqualTo(Outcome.PROMOTED);
    }

    @Test
    void whenNotEvenTheFailureCanBeWrittenNothingIsThrown() {
        UUID id = queued(Dataset.REAL);
        store.failure = new AnalyticsUnavailableException("down", null);

        assertThatCode(() -> service.run(id)).doesNotThrowAnyException();

        store.failure = null;
        assertThat(run(id).status()).as("it can be delivered again").isEqualTo(Status.QUEUED);
        service.run(id);
        assertThat(run(id).status()).isEqualTo(Status.SUCCEEDED);
    }
}
