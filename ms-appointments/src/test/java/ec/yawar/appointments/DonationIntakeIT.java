package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;

/**
 * Recording a donation at intake (YAW-240): the rules, the Idempotency-Key and the races. "Today" is the database
 * clock, which the 2090 test clock does not move, so the appointments are written directly with
 * {@link #appointmentOn}; every race is decided by the database (row lock on the appointment, advisory lock on the
 * key). The same-key tests start their requests at the same instant; the two-party races hold the appointment row
 * until every request is waiting for it, so they overlap for certain, one test per order. After each test the base class checks
 * that {@code slot.booked} equals the non-cancelled appointments, whichever side of a race won.
 */
@AbstractBookingAcceptanceIT.PatientDatabase
class DonationIntakeIT extends AbstractBookingAcceptanceIT {

    @Autowired DataSource dataSource;

    private Created point;

    private UUID today(String donor) throws Exception {
        if (point == null) {
            point = create(fixedBody("Cruz Roja Quito"));
        }
        return appointmentToday(point.id(), donor);
    }

    private UUID donationIdOf(Reply reply) {
        return UUID.fromString(JSON.readTree(reply.body()).get("donationId").asString());
    }

    // --- idempotency ------------------------------------------------------------------------------------------

    @Test
    void tenParallelRequestsWithTheSameKeyAnswer201WithTheSameDonationAndWriteOnce() throws Exception {
        UUID appointment = today(eligibleDonor());
        String key = key();
        List<Callable<Reply>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> reply(intake(appointment, key, staff("staff-1"))));
        }

        List<Reply> replies = runTogether(tasks);

        assertThat(count(replies, 201)).isEqualTo(10);
        assertThat(replies.stream().map(this::donationIdOf).distinct()).hasSize(1);
        assertThat(replies.stream().map(Reply::etag).distinct()).containsExactly("\"1\"");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
    }

    @Test
    void aRepeatAfterwardsReturnsTheStoredDonationAndPublishesNothingMore() throws Exception {
        UUID appointment = today(eligibleDonor());
        String key = key();
        Reply first = reply(intake(appointment, key, staff("staff-a")).andExpect(status().isCreated()));

        Reply repeat = reply(intake(appointment, key, staff("staff-a")).andExpect(status().isCreated()));

        assertThat(repeat.body()).isEqualTo(first.body());
        assertThat(repeat.etag()).isEqualTo("\"1\"");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT recorded_by FROM donation").query(String.class).single()).isEqualTo("staff-a");
    }

    @Test
    void theSameKeyRepeatedByAnotherStaffMemberIsAConflictAndWritesNothing() throws Exception {
        UUID appointment = today(eligibleDonor());
        String key = key();
        intake(appointment, key, staff("staff-a")).andExpect(status().isCreated());

        expectProblem(intake(appointment, key, staff("staff-b")), 409, "donation-already-recorded");

        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
        assertThat(jdbc.sql("SELECT recorded_by FROM donation").query(String.class).single()).isEqualTo("staff-a");
    }

    @Test
    void aKeyUsedForAnotherAppointmentIsRefusedAndTheOtherAppointmentIsUntouched() throws Exception {
        UUID first = today(eligibleDonor());
        UUID second = today(eligibleDonor());
        String key = key();
        intake(first, key).andExpect(status().isCreated());

        expectProblem(intake(second, key), 422, "idempotency-key-reused");

        assertThat(appointmentStatus(second)).isEqualTo("BOOKED");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(second)).isZero();
    }

    // --- races ------------------------------------------------------------------------------------------------

    @Test
    void twoStaffMembersWithDifferentKeysRecordOneDonationAndTheOtherGetsAConflict() throws Exception {
        UUID appointment = today(eligibleDonor());

        // Both requests wait for the appointment row, so they really overlap; the first one in the queue wins.
        List<Reply> replies = raceBehindTheAppointmentLock(appointment, List.of(() -> reply(intake(appointment, key())),
                () -> reply(intake(appointment, key()))));

        assertThat(replies.get(0).status()).isEqualTo(201);
        assertThat(replies.get(1).status()).isEqualTo(409);
        assertThat(replies.get(1).problem()).isEqualTo("donation-already-recorded");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
        assertThat(appointmentStatus(appointment)).isEqualTo("COMPLETED");
    }

    @Test
    void whenIntakeReachesTheAppointmentBeforeTheDonorsCancelTheDonationIsRecordedAndTheCancelIsRefused()
            throws Exception {
        String donor = eligibleDonor();
        point = create(fixedBody("Cruz Roja Quito"));
        // The slot starts later today, so the donor may still cancel it.
        UUID appointment = appointmentOn(point.id(), donor, "BOOKED", 0, false);

        List<Reply> replies = raceBehindTheAppointmentLock(appointment, List.of(() -> reply(intake(appointment, key())),
                () -> reply(cancel(donor, appointment))));

        assertThat(replies.get(0).status()).isEqualTo(201);
        assertThat(replies.get(1).status()).isEqualTo(409);
        assertThat(replies.get(1).problem()).isEqualTo("appointment-not-bookable-state");
        assertThat(appointmentStatus(appointment)).isEqualTo("COMPLETED");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
    }

    @Test
    void whenTheDonorsCancelReachesTheAppointmentBeforeIntakeTheAppointmentIsCancelledAndNothingIsRecorded()
            throws Exception {
        String donor = eligibleDonor();
        point = create(fixedBody("Cruz Roja Quito"));
        UUID appointment = appointmentOn(point.id(), donor, "BOOKED", 0, false);

        List<Reply> replies = raceBehindTheAppointmentLock(appointment, List.of(() -> reply(cancel(donor, appointment)),
                () -> reply(intake(appointment, key()))));

        assertThat(replies.get(0).status()).isEqualTo(204);
        assertThat(replies.get(1).status()).isEqualTo(409);
        assertThat(replies.get(1).problem()).isEqualTo("appointment-not-bookable-state");
        assertThat(appointmentStatus(appointment)).isEqualTo("CANCELLED");
        assertThat(donationRows()).isZero();
        assertThat(donationEvents(appointment)).isZero();
    }

    @Test
    void whenIntakeReachesTheAppointmentBeforeTheCloseOfThePointTheCloseLeavesTheCompletedAppointmentAlone()
            throws Exception {
        String donor = eligibleDonor();
        point = create(fixedBody("Cruz Roja Quito"));
        UUID appointment = appointmentOn(point.id(), donor, "BOOKED", 0, false);
        Created closing = point;

        List<Reply> replies = raceBehindTheAppointmentLock(appointment, List.of(() -> reply(intake(appointment, key())),
                () -> reply(putAsStaff(closing, edit(fixedBody("Cruz Roja Quito"), "CLOSED")))));

        assertThat(replies.get(0).status()).isEqualTo(201);
        assertThat(replies.get(1).status()).isEqualTo(200);
        assertThat(appointmentStatus(appointment)).isEqualTo("COMPLETED");
        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
    }

    @Test
    void whenTheCloseOfThePointReachesTheAppointmentBeforeIntakeTheAppointmentIsCancelledAndIntakeIsRefused()
            throws Exception {
        String donor = eligibleDonor();
        point = create(fixedBody("Cruz Roja Quito"));
        UUID appointment = appointmentOn(point.id(), donor, "BOOKED", 0, false);
        Created closing = point;

        List<Reply> replies = raceBehindTheAppointmentLock(appointment, List.of(
                () -> reply(putAsStaff(closing, edit(fixedBody("Cruz Roja Quito"), "CLOSED"))),
                () -> reply(intake(appointment, key()))));

        assertThat(replies.get(0).status()).isEqualTo(200);
        assertThat(replies.get(1).status()).isEqualTo(409);
        assertThat(replies.get(1).problem()).isEqualTo("appointment-not-bookable-state");
        assertThat(appointmentStatus(appointment)).isEqualTo("CANCELLED");
        assertThat(donationRows()).isZero();
        assertThat(donationEvents(appointment)).isZero();
    }

    /**
     * Makes the overlap certain and the order of the race known. The test holds {@code appointment FOR UPDATE} on its
     * own connection, starts the requests one at a time and, after each start, waits until one more backend of this
     * database is blocked on a lock in a {@code SELECT ... FROM appointment ... FOR UPDATE} (the way the other tests
     * of this suite wait, see PointCloseCancelsIT); only then it releases the row. The lock queue is first come, first
     * served, so the first task of the list wins and the second one finds what the first one committed.
     */
    private List<Reply> raceBehindTheAppointmentLock(UUID appointment, List<Callable<Reply>> inQueueOrder)
            throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(inQueueOrder.size());
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (PreparedStatement lock = holder.prepareStatement("SELECT id FROM appointment WHERE id = ? FOR UPDATE")) {
                lock.setObject(1, appointment);
                lock.execute();
            }
            List<Future<Reply>> futures = new ArrayList<>();
            for (int i = 0; i < inQueueOrder.size(); i++) {
                futures.add(pool.submit(inQueueOrder.get(i)));
                int waiting = i + 1;
                await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10)).until(
                        () -> jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                                        + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' "
                                        + "AND query LIKE '%FROM appointment WHERE%FOR UPDATE%'")
                                .query(Long.class).single() >= waiting);
            }
            holder.commit();
            List<Reply> replies = new ArrayList<>();
            for (Future<Reply> future : futures) {
                replies.add(future.get(120, TimeUnit.SECONDS));
            }
            return replies;
        } finally {
            pool.shutdownNow();
        }
    }

    // --- rules ------------------------------------------------------------------------------------------------

    @Test
    void anAppointmentOfAnotherDayIsRefusedAndStaysBooked() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        for (int offset : new int[] {1, -1}) {
            UUID appointment = appointmentOn(point.id(), eligibleDonor(), "BOOKED", offset, true);

            expectProblem(intake(appointment, key()), 422, "appointment-not-today");

            assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");
        }
        assertThat(donationRows()).isZero();
    }

    @Test
    void aCancelledOrNoShowAppointmentIsNotInABookableState() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        for (String status : Set.of("CANCELLED", "NO_SHOW")) {
            UUID appointment = appointmentOn(point.id(), eligibleDonor(), status, 0, true);

            expectProblem(intake(appointment, key()), 409, "appointment-not-bookable-state");

            assertThat(appointmentStatus(appointment)).isEqualTo(status);
        }
        assertThat(donationRows()).isZero();
    }

    @Test
    void aCompletedAppointmentWithAnotherKeyAnswersDonationAlreadyRecorded() throws Exception {
        UUID appointment = today(eligibleDonor());
        intake(appointment, key()).andExpect(status().isCreated());

        expectProblem(intake(appointment, key()), 409, "donation-already-recorded");

        assertThat(donationRows()).isEqualTo(1);
        assertThat(donationEvents(appointment)).isEqualTo(1);
    }

    @Test
    void aDeferredDonorIsRefusedWithTheNextEligibleDate() throws Exception {
        LocalDate next = dbToday().plusDays(30);
        UUID appointment = today(donorWith(false, next));

        expectProblem(intake(appointment, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(next.toString()));

        assertThat(donationRows()).isZero();
        assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");
    }

    @Test
    void aDonorDeferredWithoutADateIsRefusedWithoutOne() throws Exception {
        UUID appointment = today(donorWith(false, null));

        expectProblem(intake(appointment, key()), 422, "not-eligible").andExpect(jsonPath("$.nextEligibleDate").doesNotExist());

        assertThat(donationRows()).isZero();
    }

    @Test
    void aDonorWithoutAnEligibilityRowIsNotReadyAndShouldRetryShortly() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        String stranger = eligibleDonor();
        UUID appointment = appointmentToday(point.id(), stranger);
        jdbc.sql("DELETE FROM eligibility WHERE user_id = ?").param(stranger).update();

        expectProblem(intake(appointment, key()), 409, "donor-not-ready").andExpect(header().string("Retry-After", "5"));

        assertThat(donationRows()).isZero();
        assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");
    }

    @Test
    void aDonationRecordedHereWithinTheMinimumIntervalRefusesEvenIfTheProjectionIsStale() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        LocalDate last = dbToday().minusDays(30);
        insertPastDonation(donor, last);
        UUID appointment = appointmentToday(point.id(), donor);

        expectProblem(intake(appointment, key()), 422, "not-eligible")
                .andExpect(jsonPath("$.nextEligibleDate").value(last.plusMonths(3).toString()));

        assertThat(donationRows()).isEqualTo(1);
        assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");
    }

    @Test
    void aDonationOlderThanTheMinimumIntervalDoesNotBlock() throws Exception {
        point = create(fixedBody("Cruz Roja Quito"));
        String donor = eligibleDonor();
        insertPastDonation(donor, dbToday().minusMonths(4));
        UUID appointment = appointmentToday(point.id(), donor);

        intake(appointment, key()).andExpect(status().isCreated());

        assertThat(donationRows()).isEqualTo(2);
    }

    /** A COMPLETED appointment of the donor on a past local date with its donation, as an earlier intake left them. */
    private void insertPastDonation(String donor, LocalDate date) {
        UUID slot = UUID.randomUUID();
        UUID appointment = UUID.randomUUID();
        jdbc.sql("INSERT INTO slot (id, point_id, starts_at, capacity, booked) VALUES (?, ?, ?::timestamptz, 1, 1)")
                .params(slot, point.id(), date + "T15:00:00Z").update();
        jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, idempotency_key, "
                        + "version) SELECT ?, e.donor_id, s.id, s.point_id, s.starts_at, ?, 'COMPLETED', ?, 1 "
                        + "FROM slot s, eligibility e WHERE s.id = ? AND e.user_id = ?")
                .params(appointment, date, key(), slot, donor).update();
        jdbc.sql("INSERT INTO donation (id, appointment_id, donor_id, point_id, donated_at, date, recorded_by, "
                        + "idempotency_key) SELECT ?, ?, donor_id, point_id, starts_at, ?, 'staff-old', ? "
                        + "FROM appointment WHERE id = ?")
                .params(UUID.randomUUID(), appointment, date, key(), appointment).update();
    }

    // --- roles and request validation --------------------------------------------------------------------------

    @Test
    void onlyRecruitmentMayRecordADonation() throws Exception {
        String donor = eligibleDonor();
        UUID appointment = today(donor);

        intake(appointment, key(), token(donor)).andExpect(status().isForbidden());
        intake(appointment, key(), administrator()).andExpect(status().isForbidden());
        intake(appointment, key(), role("logistics")).andExpect(status().isForbidden());
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(APPOINTMENTS + "/" + appointment + "/donation").header("Idempotency-Key", key()))
                .andExpect(status().isUnauthorized());

        assertThat(donationRows()).isZero();
        assertThat(appointmentStatus(appointment)).isEqualTo("BOOKED");
    }

    @Test
    void theIdempotencyKeyIsRequiredAndValidated() throws Exception {
        UUID appointment = today(eligibleDonor());

        expectProblem(intake(appointment, null), 400, "idempotency-key-required");
        expectProblem(intake(appointment, " "), 400, "idempotency-key-required");
        expectProblem(intake(appointment, "short"), 400, "idempotency-key-invalid");
        expectProblem(intake(appointment, "x".repeat(65)), 400, "idempotency-key-invalid");

        assertThat(donationRows()).isZero();
    }

    @Test
    void anUnknownAppointmentIs404AndAMalformedIdIs400() throws Exception {
        expectProblem(intake(UUID.randomUUID(), key()), 404, "appointment-not-found");
        expectProblem(mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                .post(APPOINTMENTS + "/not-a-uuid/donation").with(staff("staff-1")).header("Idempotency-Key", key())),
                400, "invalid-request");
    }
}
