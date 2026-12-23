package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.infrastructure.scheduling.SlotGenerationJob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;

@Import(SlotGenerationJobIT.FixedClockConfig.class)
class SlotGenerationJobIT extends AbstractPersistenceIT {

    /** Fixed, so a run cannot straddle 00:00 America/Guayaquil. */
    @TestConfiguration(proxyBeanMethods = false)
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(Instant.parse("2027-06-14T11:00:00Z"), ZoneOffset.UTC);
        }
    }

    @Autowired DonationPointRepository points;
    @Autowired SlotGenerationJob job;
    @Autowired DataSource dataSource;
    @Autowired ScheduledAnnotationBeanPostProcessor scheduling;

    private long slotCount() {
        return jdbc.sql("SELECT count(*) FROM slot").query(Long.class).single();
    }

    @Test
    void jobIsRegisteredAsAScheduledTask() {
        assertThat(scheduling.getScheduledTasks()).anyMatch(t -> t.getTask().toString()
                .endsWith("SlotGenerationJob.scheduled"));
    }

    @Test
    void generatesSlotsForOpenPointsOnly() {
        points.save(fixedPoint("Open"));
        var closed = fixedPoint("Closed");
        closed.close();
        points.save(closed);

        SlotGenerationJob.Result result = job.run();

        assertThat(result.skipped()).isFalse();
        assertThat(result.failedPoints()).isZero();
        assertThat(result.inserted()).isPositive();
        assertThat(slotCount()).isEqualTo(result.inserted());
        assertThat(jdbc.sql("SELECT count(DISTINCT point_id) FROM slot").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void runningTwiceInsertsNothingTheSecondTime() {
        points.save(fixedPoint("Open"));

        int first = job.run().inserted();

        assertThat(job.run().inserted()).isZero();
        assertThat(slotCount()).isEqualTo(first);
    }

    @Test
    void aBadStoredPointDoesNotStopTheOthers() {
        points.save(fixedPoint("Good"));
        UUID bad = UUID.randomUUID();
        // Passes the table constraints but not the domain rules (blank name): loading it fails.
        jdbc.sql("INSERT INTO donation_point (id, type, name, address, lat, lon) VALUES (?, 'FIXED', '', 'x', 0, 0)")
                .param(bad).update();
        jdbc.sql("INSERT INTO point_schedule (point_id, day_of_week, opens, closes, slot_minutes, capacity) "
                + "VALUES (?, 1, '08:00', '12:00', 60, 2)").param(bad).update();

        SlotGenerationJob.Result result = job.run();

        assertThat(result.failedPoints()).isEqualTo(1);
        assertThat(result.inserted()).isPositive();
        assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE point_id = ?").param(bad).query(Long.class).single())
                .isZero();
        assertThat(slotCount()).isEqualTo(result.inserted());
    }

    @Test
    void skipsWhenAnotherSessionHoldsTheAdvisoryLock() throws Exception {
        points.save(fixedPoint("Open"));
        try (Connection other = dataSource.getConnection()) {
            lockFunction(other, "pg_advisory_lock");

            SlotGenerationJob.Result blocked = job.run();

            assertThat(blocked.skipped()).isTrue();
            assertThat(slotCount()).isZero();
            lockFunction(other, "pg_advisory_unlock");
        }

        assertThat(job.run().inserted()).isPositive();
    }

    private static void lockFunction(Connection c, String function) throws Exception {
        try (PreparedStatement ps = c.prepareStatement(
                "SELECT " + function + "(hashtextextended(?, 0))")) {
            ps.setString(1, SlotGenerationJob.LOCK_NAME);
            ps.execute();
        }
    }

    /**
     * An edit that is still uncommitted holds the point row. The job must wait for it (FOR SHARE) and then generate
     * from the edited schedule; reading the point without a lock would insert slots of the old schedule that the
     * edit's cleanup, already done, would never remove.
     */
    @Test
    void jobWaitsForAnUncommittedEditAndGeneratesFromTheNewSchedule() throws Exception {
        DonationPoint point = points.save(fixedPoint("Edited"));
        UUID id = point.getId().value();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection editor = dataSource.getConnection()) {
            editor.setAutoCommit(false);
            // What UpdatePointUseCase does: bump the point (row lock), then replace the schedules.
            exec(editor, "UPDATE donation_point SET name = 'Edited 2', version = version + 1 WHERE id = '" + id + "'");
            exec(editor, "DELETE FROM point_schedule WHERE point_id = '" + id + "'");
            exec(editor, "INSERT INTO point_schedule (point_id, day_of_week, opens, closes, slot_minutes, capacity) "
                    + "SELECT '" + id + "', d, '14:00', '16:00', 30, 2 FROM generate_series(1, 7) d");

            Future<SlotGenerationJob.Result> run = pool.submit(job::run);

            awaitJobBlockedOnThePointRow(editor);
            assertThat(run.isDone()).as("the job read the point without waiting for the edit").isFalse();
            assertThat(slotCount()).isZero();

            editor.commit();
            SlotGenerationJob.Result result = run.get(20, TimeUnit.SECONDS);

            assertThat(result.failedPoints()).isZero();
            assertThat(result.inserted()).isPositive();
            // Only the new 14:00-16:00 window (local time), none of the old 08:00-12:00 one.
            assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE (starts_at AT TIME ZONE 'America/Guayaquil')::time "
                    + "< '14:00' OR (starts_at AT TIME ZONE 'America/Guayaquil')::time >= '16:00'")
                    .query(Long.class).single()).isZero();
            assertThat(jdbc.sql("SELECT DISTINCT capacity FROM slot").query(Integer.class).list()).containsExactly(2);
        } finally {
            pool.shutdownNow();
        }
    }

    private void awaitJobBlockedOnThePointRow(Connection editor) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
        while (System.nanoTime() < deadline) {
            Long waiting = jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE wait_event_type = 'Lock' "
                    + "AND query LIKE '%donation_point%FOR SHARE%' AND pid <> pg_backend_pid()")
                    .query(Long.class).single();
            if (waiting > 0) {
                return;
            }
            TimeUnit.MILLISECONDS.sleep(10); // polling the database, not waiting for an outcome
        }
        editor.rollback();
        throw new AssertionError("the job never waited for the lock of the point row");
    }

    private static void exec(Connection c, String sql) throws Exception {
        try (var st = c.createStatement()) {
            st.execute(sql);
        }
    }

    @Test
    void concurrentRunsProduceNoDuplicates() throws Exception {
        points.save(fixedPoint("A"));
        points.save(fixedPoint("B"));
        int threads = 6;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<SlotGenerationJob.Result>> results = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            results.add(pool.submit(() -> {
                start.await();
                return job.run();
            }));
        }
        start.countDown();
        int totalInserted = 0;
        for (Future<SlotGenerationJob.Result> f : results) {
            totalInserted += f.get().inserted();
        }
        pool.shutdown();

        assertThat(slotCount()).isEqualTo(totalInserted).isPositive();
        assertThat(jdbc.sql("SELECT count(*) FROM (SELECT point_id, starts_at FROM slot GROUP BY 1, 2 HAVING count(*) > 1) d")
                .query(Long.class).single()).isZero();
    }
}
