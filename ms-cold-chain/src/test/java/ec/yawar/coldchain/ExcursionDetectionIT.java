package ec.yawar.coldchain;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

/**
 * The fridge range is 2 to 6; the alert threshold is 0 (the first out-of-range reading starts the excursion) and the
 * allowed time 30 s (application.yml), so a run of 8 degrees from T to T+30s exceeds it.
 */
class ExcursionDetectionIT extends AbstractExcursionIT {

    static final String STARTED = "coldchain.excursion.started";
    static final String DETECTED = "coldchain.excursion.detected";
    static final String CLOSED = "coldchain.excursion.closed";

    @Test
    void theFirstOutOfRangeReadingStartsOneExcursionItExceedsTheAllowedTimeOnceAndTheReturnClosesItOnce() {
        UUID fridge = fridge();

        process(fridge, 0, 4.0, 10, 4.1, 20, 8.0, 30, 8.2, 40, 8.4, 50, 8.1);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "OPEN");
        assertThat(instant(excursions(fridge).get(0).get("started_at"))).isEqualTo(at(20));
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);

        process(fridge, 60, 5.0, 70, 4.5);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        assertThat(instant(excursions(fridge).get(0).get("ended_at"))).isEqualTo(at(60));
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }

    @Test
    void theEventsCarryIdentifiersAndMeasurementsOnly() {
        UUID fridge = fridge();
        process(fridge, 0, 8.0, 40, 8.5);
        process(fridge, 50, 4.0);

        var rows = jdbc.sql("SELECT routing_key, aggregate_type, aggregate_version, payload::text AS p FROM outbox "
                + "WHERE payload ->> 'fridgeId' = ? ORDER BY aggregate_version").param(fridge.toString())
                .query().listOfRows();

        assertThat(rows).hasSize(3);
        assertThat(rows.get(0)).containsEntry("routing_key", STARTED).containsEntry("aggregate_type", "excursion")
                .containsEntry("aggregate_version", 1L);
        assertThat(rows.get(1)).containsEntry("routing_key", DETECTED).containsEntry("aggregate_version", 2L);
        assertThat(rows.get(2)).containsEntry("routing_key", CLOSED).containsEntry("aggregate_version", 3L);
        assertThat(rows.get(0).get("p").toString()).contains("\"fridgeId\"", "\"label\"", "\"temperature\"",
                "\"startedAt\"", "\"excursionId\"", "\"locationId\"", "\"rangeMin\"", "\"rangeMax\"", "\"detectedAt\"",
                "\"detectedLate\"");
        assertThat(rows.get(1).get("p").toString()).contains("\"exceededAt\"", "\"allowedSeconds\"", "\"detectedLate\"");
        assertThat(rows.get(2).get("p").toString()).contains("\"durationSeconds\"", "\"endedAt\"",
                "\"exceededAllowedTime\"");
    }

    @Test
    void theSameReadingsAgainAndAgainChangeNothing() {
        UUID fridge = fridge();
        Object[] run = {0, 8.0, 15, 8.1, 40, 8.3};

        for (int i = 0; i < 3; i++) {
            process(fridge, run);
        }

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
    }

    @Test
    void everyLeaveOfTheRangeIsAnAlertedExcursionButNoShortOneExceedsTheAllowedTime() {
        UUID fridge = fridge();

        process(fridge, 0, 4.0, 10, 7.0, 20, 7.2, 25, 4.0, 40, 7.1, 50, 7.0, 55, 4.0, 70, 7.2, 80, 4.2);

        assertThat(excursions(fridge)).hasSize(3).allSatisfy(e -> assertThat(e).containsEntry("status", "CLOSED"));
        assertThat(outbox(STARTED, fridge)).isEqualTo(3);
        assertThat(outbox(CLOSED, fridge)).isEqualTo(3);
        assertThat(outbox(DETECTED, fridge)).isZero();
    }

    @Test
    void aRunSplitAcrossBatchesIsOneExcursionStartedAtItsFirstReading() {
        UUID fridge = fridge();

        process(fridge, 0, 8.0, 10, 8.1);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox(DETECTED, fridge)).isZero();
        process(fridge, 20, 8.1, 30, 8.2);
        process(fridge, 40, 8.3);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(instant(excursions(fridge).get(0).get("started_at"))).isEqualTo(at(0));
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
    }

    @Test
    void readingsInAnyOrderGiveOneExcursionAndALateOneNeverMovesItsStart() {
        UUID inOrder = fridge();
        UUID shuffled = fridge();

        process(inOrder, 0, 4.0, 10, 8.0, 20, 8.1, 30, 8.2, 40, 8.3, 50, 8.4);
        process(shuffled, 50, 8.4, 20, 8.1, 0, 4.0, 40, 8.3);
        // The excursion is already open (from the reading at 20 s); these arrive late and change nothing.
        process(shuffled, 30, 8.2);
        process(shuffled, 10, 8.0);

        assertThat(instant(excursions(inOrder).get(0).get("started_at"))).isEqualTo(at(10));
        assertThat(excursions(shuffled)).hasSize(1);
        assertThat(instant(excursions(shuffled).get(0).get("started_at"))).isEqualTo(at(20));
        assertThat(outbox(STARTED, shuffled)).isEqualTo(1);
        assertThat(outbox(DETECTED, shuffled)).isEqualTo(1);
    }

    @Test
    void anExcursionThatBeginsAndEndsInsideOneBatchIsRecordedAndClosed() {
        UUID fridge = fridge();

        process(fridge, 0, 4.0, 10, 8.0, 50, 8.1, 60, 4.0, 70, 4.1);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        assertThat(instant(excursions(fridge).get(0).get("started_at"))).isEqualTo(at(10));
        assertThat(instant(excursions(fridge).get(0).get("ended_at"))).isEqualTo(at(60));
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }

    @Test
    void aLateReadingNeverReopensAClosedExcursion() {
        UUID fridge = fridge();
        process(fridge, 0, 8.0, 40, 8.2, 60, 4.0);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");

        // Delivered after the recovery, but measured during the excursion; and one even older.
        process(fridge, 45, 8.3, 20, 8.1);
        process(fridge, 30, 9.0);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }

    @Test
    void aNewRunAfterTheRecoveryIsANewExcursion() {
        UUID fridge = fridge();
        process(fridge, 0, 8.0, 40, 8.2, 60, 4.0);

        process(fridge, 100, 8.0, 140, 8.1);

        assertThat(excursions(fridge)).hasSize(2);
        assertThat(excursions(fridge).get(1)).containsEntry("status", "OPEN");
        assertThat(outbox(STARTED, fridge)).isEqualTo(2);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(2);
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }

    @Test
    void inRangeReadingsFromBeforeTheStartDoNotCloseTheOpenExcursionAfterABacklog() {
        UUID fridge = fridge();
        // The fridge was fine at 0 s; the backlog then brings the first out-of-range reading and, in the next batch, a
        // later one: the in-range reading at 0 s is in the lookback of both windows and must not end the excursion.
        store(fridge, 0, 4.0);
        process(fridge, 100, 8.0);
        process(fridge, 110, 8.1);

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "OPEN");
        assertThat(outbox(CLOSED, fridge)).isZero();
    }

    @Test
    void readingsOfAnUnregisteredSensorCannotHaveAnExcursion() {
        UUID stranger = UUID.randomUUID();

        process(stranger, 0, 9.0, 60, 9.0);

        assertThat(readings(stranger)).isEqualTo(2);
        assertThat(excursions(stranger)).isEmpty();
        assertThat(outbox(STARTED, stranger)).isZero();
    }

    @Test
    void anExcursionFoundWhileTheIngestionLaggedIsStillRecordedAndPublishedFlaggedLate() {
        UUID fridge = fridge();

        // Three hours old when processed: more than the 15 minutes after which a transition is "late".
        processing.process(List.of(raw(fridge, T.minusSeconds(3 * 3600), 9.0),
                raw(fridge, T.minusSeconds(3 * 3600 - 40), 9.1), raw(fridge, T.minusSeconds(3 * 3600 - 60), 4.0)));

        assertThat(readings(fridge)).isEqualTo(3);
        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        for (String key : List.of(STARTED, DETECTED)) {
            assertThat(jdbc.sql("SELECT payload ->> 'detectedLate' FROM outbox WHERE routing_key = ? AND payload ->> "
                    + "'fridgeId' = ?").params(key, fridge.toString()).query(String.class).single())
                    .as(key).isEqualTo("true");
        }
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }

    @Test
    void aFreshExcursionIsNotFlaggedLate() {
        UUID fridge = fridge();

        process(fridge, 0, 8.0);

        assertThat(jdbc.sql("SELECT payload ->> 'detectedLate' FROM outbox WHERE routing_key = ? AND payload ->> "
                + "'fridgeId' = ?").params(STARTED, fridge.toString()).query(String.class).single())
                .isEqualTo("false");
    }

    @Test
    void aReadingDaysLateReadsOnlyItsOwnNeighbourhoodNotTheRecentRun() {
        UUID fridge = fridge();
        // A recent run out of range exists but has not been evaluated (stored directly). A reading three days old arrives:
        // its window ends a few minutes after it, so the recent run is not read and no excursion appears out of nothing.
        for (long s = 0; s <= 120; s += 10) {
            store(fridge, s, 8.0);
        }

        processing.process(List.of(raw(fridge, T.minus(Duration.ofDays(3)), 4.0)));

        assertThat(readings(fridge)).isEqualTo(14);
        assertThat(excursions(fridge)).isEmpty();
    }

    @Test
    void manyTransactionsThatAllSeeTheRunOpenItOnlyOnce() throws Exception {
        UUID fridge = fridge();
        // The sustained run is committed without detection, so each of the 8 transactions below sees it and tries to open.
        for (long s = 0; s <= 60; s += 10) {
            store(fridge, s, 8.0);
        }
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                done.add(pool.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    process(fridge, 70 + n, 8.5);
                    return null;
                }));
            }
            for (Future<?> f : done) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(outbox(STARTED, fridge)).isEqualTo(1);
        assertThat(outbox(DETECTED, fridge)).isEqualTo(1);
    }

    @Test
    void manyTransactionsThatAllSeeTheReturnCloseItOnlyOnce() throws Exception {
        UUID fridge = fridge();
        process(fridge, 0, 8.0, 40, 8.2);
        assertThat(excursions(fridge)).hasSize(1);
        store(fridge, 50, 4.0);
        int threads = 8;
        CyclicBarrier start = new CyclicBarrier(threads);
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        try {
            List<Future<?>> done = new ArrayList<>();
            for (int i = 0; i < threads; i++) {
                int n = i;
                done.add(pool.submit(() -> {
                    start.await(20, TimeUnit.SECONDS);
                    process(fridge, 60 + n, 4.0);
                    return null;
                }));
            }
            for (Future<?> f : done) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(excursions(fridge)).hasSize(1);
        assertThat(excursions(fridge).get(0)).containsEntry("status", "CLOSED");
        assertThat(outbox(CLOSED, fridge)).isEqualTo(1);
    }
}
