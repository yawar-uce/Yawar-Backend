package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ec.yawar.appointments.infrastructure.scheduling.NoShowJob;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.scheduling.annotation.Scheduled;

/**
 * The NO_SHOW job (YAW-240): BOOKED appointments of a past local date (database clock) become NO_SHOW. The job is
 * called directly (its cron triggers are switched off in the it profile). Where a test needs one particular
 * interleaving it holds the row or the advisory lock in a plain JDBC connection, so nothing depends on timing.
 */
class NoShowJobIT extends AbstractBookingAcceptanceIT {

    @Autowired NoShowJob job;
    @Autowired DataSource dataSource;

    private Map<String, Object> row(UUID appointment) {
        return jdbc.sql("SELECT status, version FROM appointment WHERE id = ?").param(appointment).query().singleRow();
    }

    @Test
    void aPastBookedAppointmentBecomesNoShowAndTodayAndTheFutureAreUntouched() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID yesterday = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);
        UUID weekAgo = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -7, true);
        UUID today = appointmentToday(point.id(), eligibleDonor());
        UUID tomorrow = appointmentOn(point.id(), eligibleDonor(), "BOOKED", 1, true);
        UUID completed = appointmentOn(point.id(), eligibleDonor(), "COMPLETED", -1, true);
        UUID cancelled = appointmentOn(point.id(), eligibleDonor(), "CANCELLED", -1, true);
        UUID futureBooking = bookOk(eligibleDonor(), slotId(point, TODAY.plusDays(2), "14:00"));
        long outboxBefore = jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single();
        List<String> slotsBefore = jdbc.sql("SELECT id || ' ' || booked FROM slot ORDER BY id").query(String.class).list();

        NoShowJob.Result result = job.run();

        assertThat(result.skipped()).isFalse();
        assertThat(result.marked()).isEqualTo(2);
        assertThat(row(yesterday)).containsEntry("status", "NO_SHOW").containsEntry("version", 1L);
        assertThat(row(weekAgo)).containsEntry("status", "NO_SHOW").containsEntry("version", 1L);
        for (UUID untouched : List.of(today, tomorrow, futureBooking)) {
            assertThat(row(untouched)).containsEntry("status", "BOOKED").containsEntry("version", 0L);
        }
        assertThat(row(completed)).containsEntry("status", "COMPLETED");
        assertThat(row(cancelled)).containsEntry("status", "CANCELLED");
        // The places stay taken (the base class checks booked = non-cancelled appointments after the test) and
        // nothing is published.
        assertThat(jdbc.sql("SELECT id || ' ' || booked FROM slot ORDER BY id").query(String.class).list())
                .isEqualTo(slotsBefore);
        assertThat(jdbc.sql("SELECT count(*) FROM outbox").query(Long.class).single()).isEqualTo(outboxBefore);
        // A second run finds nothing.
        assertThat(job.run().marked()).isZero();
    }

    @Test
    void afterTheJobTheDonorCanBookAgain() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        appointmentOn(point.id(), donor, "BOOKED", -1, true);
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        // RN-02: while the old appointment is BOOKED the donor cannot book another one.
        expectProblem(book(donor, slot, key()), 409, "already-booked");

        job.run();

        book(donor, slot, key()).andExpect(status().isCreated());
    }

    @Test
    void manyRowsAreMarkedInBatches() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        jdbc.sql("INSERT INTO slot (id, point_id, starts_at, capacity, booked) SELECT gen_random_uuid(), ?, "
                + "now() - interval '2 days' - g * interval '1 second', 1, 1 FROM generate_series(1, 1200) g")
                .param(point.id()).update();
        jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                + "idempotency_key, version) SELECT gen_random_uuid(), gen_random_uuid(), s.id, s.point_id, "
                + "s.starts_at, (s.starts_at AT TIME ZONE 'America/Guayaquil')::date, 'BOOKED', "
                + "gen_random_uuid()::text, 0 FROM slot s WHERE s.point_id = ? AND s.booked = 1").param(point.id())
                .update();

        NoShowJob.Result result = job.run();

        assertThat(result.marked()).isEqualTo(1200);
        assertThat(jdbc.sql("SELECT count(*) FROM appointment WHERE status = 'NO_SHOW'").query(Long.class).single())
                .isEqualTo(1200);
    }

    @Test
    void aRowHeldByAnotherTransactionIsSkippedAndTakenByTheNextRun() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID completedByIntake = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);
        UUID held = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);
        UUID free = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);

        // Intake (or any writer) holds two rows at the moment the job runs; one is completed by it.
        try (Connection writer = dataSource.getConnection()) {
            writer.setAutoCommit(false);
            try (PreparedStatement lock = writer.prepareStatement(
                    "SELECT id FROM appointment WHERE id IN (?, ?) FOR UPDATE")) {
                lock.setObject(1, completedByIntake);
                lock.setObject(2, held);
                lock.executeQuery().close();
            }
            try (PreparedStatement complete = writer.prepareStatement(
                    "UPDATE appointment SET status = 'COMPLETED', version = version + 1 WHERE id = ?")) {
                complete.setObject(1, completedByIntake);
                complete.executeUpdate();
            }

            NoShowJob.Result whileHeld = job.run();

            assertThat(whileHeld.marked()).isEqualTo(1);
            assertThat(row(free)).containsEntry("status", "NO_SHOW");
            writer.commit();
        }

        // The writer won its row; the held one was only skipped, so the next run takes it.
        assertThat(row(completedByIntake)).containsEntry("status", "COMPLETED");
        assertThat(row(held)).containsEntry("status", "BOOKED");
        assertThat(job.run().marked()).isEqualTo(1);
        assertThat(row(held)).containsEntry("status", "NO_SHOW");
        assertThat(row(completedByIntake)).containsEntry("status", "COMPLETED").containsEntry("version", 1L);
    }

    @Test
    void whenTheJobCommitsFirstIntakeFindsNoShowAndRecordsNothing() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID missed = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);
        job.run();

        // The state is checked before the day, so a NO_SHOW is a conflict, not "not today".
        expectProblem(intake(missed, key()), 409, "appointment-not-bookable-state");

        assertThat(donationRows()).isZero();
        assertThat(row(missed)).containsEntry("status", "NO_SHOW");
    }

    @Test
    void aSecondInstanceWhileTheFirstHoldsTheLockSkipsTheRun() throws Exception {
        Created point = create(fixedBody("Cruz Roja Quito"));
        UUID missed = appointmentOn(point.id(), eligibleDonor(), "BOOKED", -1, true);

        try (Connection otherInstance = dataSource.getConnection()) {
            try (PreparedStatement lock = otherInstance.prepareStatement(
                    "SELECT pg_advisory_lock(hashtextextended(?, 0))")) {
                lock.setString(1, NoShowJob.LOCK_NAME);
                lock.executeQuery().close();
            }
            try {
                NoShowJob.Result result = job.run();

                assertThat(result.skipped()).isTrue();
                assertThat(result.marked()).isZero();
                assertThat(row(missed)).containsEntry("status", "BOOKED");
            } finally {
                unlock(otherInstance);
            }
        }

        NoShowJob.Result afterwards = job.run();
        assertThat(afterwards.skipped()).isFalse();
        assertThat(afterwards.marked()).isEqualTo(1);
    }

    private static void unlock(Connection c) throws SQLException {
        try (PreparedStatement ps = c.prepareStatement("SELECT pg_advisory_unlock(hashtextextended(?, 0))")) {
            ps.setString(1, NoShowJob.LOCK_NAME);
            ps.executeQuery().close();
        }
    }

    @Test
    void itRunsEveryHourAndFiveMinutesAfterTheLocalMidnight() throws Exception {
        var method = NoShowJob.class.getDeclaredMethod("scheduled");

        List<Scheduled> triggers = List.of(method.getAnnotationsByType(Scheduled.class));

        assertThat(triggers).hasSize(2);
        assertThat(triggers).extracting(Scheduled::zone).containsOnly("America/Guayaquil");
        assertThat(triggers).extracting(Scheduled::cron).anyMatch(c -> c.endsWith(":0 0 * * * *}"))
                .anyMatch(c -> c.endsWith(":0 5 0 * * *}"));
    }
}
