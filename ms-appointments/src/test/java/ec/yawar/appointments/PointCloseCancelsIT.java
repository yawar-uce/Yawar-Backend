package ec.yawar.appointments;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import io.micrometer.core.instrument.MeterRegistry;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.JsonNode;

/**
 * RN-04 / HU-10 scenario 2: closing a point cancels its future BOOKED appointments with reason POINT_CLOSED and
 * announces each one through the outbox, in the transaction of the close. The races are decided by the database: where
 * a test needs one particular interleaving it holds the locks of the other side in a plain JDBC transaction (what a
 * booking, cancel or reschedule would hold), so the order does not depend on timing; the parallel tests then start
 * the requests at the same instant. After every test the base class checks that each slot's {@code booked} equals its
 * non-cancelled appointments.
 *
 * <p>The slots that an appointment references stay after the close, cancelled appointments included: the appointment
 * keeps its {@code slotId}, a replay of its booking finds it, and the {@code slotId} of its event names a row. The
 * other free future slots of the point are deleted. Where a race test needs a slot that the close cannot delete, it
 * books one place beforehand.
 */
@AbstractBookingAcceptanceIT.PatientDatabase
class PointCloseCancelsIT extends AbstractBookingAcceptanceIT {

    private static final String NAME = "Cruz Roja Quito";

    @Autowired DataSource dataSource;
    @Autowired MeterRegistry meters;

    /** An appointment made for the test. */
    private record Booking(UUID appointment, String donor, UUID slot) {
    }

    private ResultActions close(Created point) throws Exception {
        return putAsStaff(point, edit(fixedBody(NAME), "CLOSED"));
    }

    private Booking bookOne(Created point, int day, String time) throws Exception {
        UUID slot = slotId(point, TODAY.plusDays(day), time);
        String donor = eligibleDonor();
        return new Booking(bookOk(donor, slot), donor, slot);
    }

    private long slotRows(UUID slot) {
        return jdbc.sql("SELECT count(*) FROM slot WHERE id = ?").param(slot).query(Long.class).single();
    }

    private Map<String, Object> appointmentRow(UUID id) {
        return jdbc.sql("SELECT status, cancel_reason, version, slot_id, point_id FROM appointment WHERE id = ?")
                .param(id).query().singleRow();
    }

    private List<Map<String, Object>> events(UUID appointment) {
        return jdbc.sql("SELECT event_type, payload->>'reason' AS reason, payload->>'slotId' AS slot, "
                        + "payload->>'pointId' AS point, payload->>'date' AS date FROM outbox "
                        + "WHERE aggregate_id = ? ORDER BY created_at")
                .param(appointment.toString()).query().listOfRows();
    }

    private long eventsOfPoint(Created point, String type) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE event_type = ? AND payload->>'pointId' = ?")
                .params(type, point.id().toString()).query(Long.class).single();
    }

    private long bookedAppointmentsOf(Created point) {
        return jdbc.sql("SELECT count(*) FROM appointment WHERE point_id = ? AND status = 'BOOKED'")
                .param(point.id()).query(Long.class).single();
    }

    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";

    // --- the scenario ---------------------------------------------------------------------------------------------

    @Test
    void closingAPointCancelsEveryFutureBookedAppointmentAndAnnouncesEachOne() throws Exception {
        Created point = create(fixedBody(NAME));
        List<Booking> bookings = new ArrayList<>();
        for (int i = 0; i < 6; i++) {
            bookings.add(bookOne(point, 1 + i % 3, i % 2 == 0 ? "14:00" : "15:00"));
        }

        close(point).andExpect(status().isOk());

        for (Booking b : bookings) {
            Map<String, Object> row = appointmentRow(b.appointment());
            assertThat(row.get("status")).isEqualTo("CANCELLED");
            assertThat(row.get("cancel_reason")).isEqualTo("POINT_CLOSED");
            assertThat(((Number) row.get("version")).longValue()).isEqualTo(1);
            List<Map<String, Object>> events = events(b.appointment());
            assertThat(events).extracting(e -> e.get("event_type")).containsExactly(BOOKED, CANCELLED);
            Map<String, Object> cancelled = events.get(1);
            assertThat(cancelled.get("reason")).isEqualTo("POINT_CLOSED");
            assertThat(cancelled.get("slot")).isEqualTo(b.slot().toString());
            assertThat(cancelled.get("point")).isEqualTo(point.id().toString());
            // the appointment keeps its slot, and so does what the donor reads and what the event names
            assertThat(row.get("slot_id")).isEqualTo(b.slot());
            assertThat(slotRows(b.slot())).as("the slot of the cancelled event exists").isEqualTo(1);
            JsonNode mine = mineItems(b.donor()).get(0);
            assertThat(mine.get("status").asString()).isEqualTo("CANCELLED");
            assertThat(mine.get("cancelReason").asString()).isEqualTo("POINT_CLOSED");
            assertThat(mine.get("slotId").asString()).isEqualTo(b.slot().toString());
            getOne(b.donor(), b.appointment()).andExpect(status().isOk())
                    .andExpect(jsonPath("$.slotId").value(b.slot().toString()))
                    .andExpect(jsonPath("$.status").value("CANCELLED"));
        }
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(6);
        assertThat(bookedAppointmentsOf(point)).isZero();
        // Only the slots that appointments reference are left: the rest of the free future slots went with the close.
        assertThat(slotCount(point.id())).as("only the referenced slots are left on the closed point")
                .isEqualTo(bookings.stream().map(Booking::slot).distinct().count());
        assertThat(jdbc.sql("SELECT sum(booked) FROM slot WHERE point_id = ?").param(point.id()).query(Long.class)
                .single()).as("every place was counted back").isZero();
    }

    @Test
    void replayingTheOriginalBookingAfterTheCloseAnswers201WithTheStoredCancelledAppointment() throws Exception {
        Created point = create(fixedBody(NAME));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        String donor = eligibleDonor();
        String key = key();
        UUID appointment = idOf(book(donor, slot, key).andExpect(status().isCreated()));

        close(point).andExpect(status().isOk());

        book(donor, slot, key).andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(appointment.toString()))
                .andExpect(jsonPath("$.slotId").value(slot.toString()))
                .andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.cancelReason").value("POINT_CLOSED"));
        assertThat(appointmentRows()).isEqualTo(1);
        assertThat(eventsOfPoint(point, BOOKED)).isEqualTo(1);
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(1);
    }

    @Test
    void aBookingAfterTheCloseIsRefusedAsPointClosedWhenTheSlotWasKeptAndAsNotFoundWhenItWasFree() throws Exception {
        Created point = create(fixedBody(NAME));
        UUID withAppointment = slotId(point, TODAY.plusDays(2), "14:00");
        UUID free = slotId(point, TODAY.plusDays(2), "15:00");
        bookOk(eligibleDonor(), withAppointment);

        close(point).andExpect(status().isOk());

        expectProblem(book(eligibleDonor(), withAppointment, key()), 422, "point-closed");
        // The free slot was deleted by the close, so there is no row left to say which point it belonged to.
        expectProblem(book(eligibleDonor(), free, key()), 404, "slot-not-found");
        assertThat(appointmentRows()).isEqualTo(1);
    }

    @Test
    void anAppointmentWhoseSlotAlreadyStartedIsLeftAloneForTheNoShowTask() throws Exception {
        Created point = create(fixedBody(NAME));
        Booking future = bookOne(point, 2, "14:00");
        // A BOOKED appointment of a slot that started long ago (booking refuses such slots: written directly).
        UUID pastSlot = UUID.randomUUID();
        UUID pastAppointment = UUID.randomUUID();
        jdbc.sql("INSERT INTO slot (id, point_id, starts_at, capacity, booked) VALUES (?, ?, ?::timestamptz, 2, 1)")
                .params(pastSlot, point.id(), "2020-01-10T19:00:00Z").update();
        jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                        + "idempotency_key, version) VALUES (?, ?, ?, ?, ?::timestamptz, ?::date, 'BOOKED', ?, 0)")
                .params(pastAppointment, UUID.randomUUID(), pastSlot, point.id(), "2020-01-10T19:00:00Z",
                        "2020-01-10", key())
                .update();

        close(point).andExpect(status().isOk());

        assertThat(appointmentRow(future.appointment()).get("status")).isEqualTo("CANCELLED");
        assertThat(appointmentRow(pastAppointment).get("status")).isEqualTo("BOOKED");
        assertThat(events(pastAppointment)).isEmpty();
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(1);
    }

    @Test
    void closingAgainPublishesNothingMoreEvenWhenRepeatedAtTheSameTime() throws Exception {
        Created point = create(fixedBody(NAME));
        for (int i = 0; i < 4; i++) {
            bookOne(point, 1 + i, "14:00");
        }
        close(point).andExpect(status().isOk());
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(4);
        List<Map<String, Object>> before = jdbc.sql("SELECT id, version FROM appointment ORDER BY id").query()
                .listOfRows();

        close(point).andExpect(status().isOk());
        List<Reply> parallel = runTogether(List.of(() -> reply(close(point)), () -> reply(close(point)),
                () -> reply(close(point)), () -> reply(close(point))));

        assertThat(parallel).extracting(Reply::status).containsOnly(200);
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(4);
        assertThat(jdbc.sql("SELECT id, version FROM appointment ORDER BY id").query().listOfRows()).isEqualTo(before);
    }

    @Test
    void parallelFirstClosesCancelEachAppointmentExactlyOnce() throws Exception {
        Created point = create(fixedBody(NAME));
        for (int i = 0; i < 6; i++) {
            bookOne(point, 1 + i % 3, "15:00");
        }

        List<Reply> replies = runTogether(List.of(() -> reply(close(point)), () -> reply(close(point)),
                () -> reply(close(point)), () -> reply(close(point))));

        assertThat(replies).extracting(Reply::status).containsOnly(200);
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(6);
        assertThat(bookedAppointmentsOf(point)).isZero();
    }

    // --- a booking racing the close ----------------------------------------------------------------------------

    @Test
    void aBookingThatStartsAfterTheCloseCommittedIsRefusedAsPointClosed() throws Exception {
        Created point = create(fixedBody(NAME));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        String donor = eligibleDonor();
        // The slot row is still there for the booking to find: the close commits first, as if it had just run.
        try (Connection closing = dataSource.getConnection()) {
            closing.setAutoCommit(false);
            execute(closing, "UPDATE donation_point SET status = 'CLOSED', version = version + 1 WHERE id = ?",
                    point.id());
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<Reply> booking = pool.submit(() -> reply(book(donor, slot, key())));
                // the booking waits for the point row
                awaitABackendWaitingForALockIn("FROM donation_point WHERE id%FOR SHARE");
                closing.commit();

                Reply reply = booking.get(120, TimeUnit.SECONDS);
                assertThat(reply.status()).isEqualTo(422);
                assertThat(reply.problem()).isEqualTo("point-closed");
            } finally {
                pool.shutdownNow();
                closing.rollback();
            }
        }
        assertThat(appointmentRows()).isZero();
        assertThat(eventsOfPoint(point, BOOKED)).isZero();
    }

    @Test
    void aBookingWaitingForTheCloseOfAPointWhoseFreeSlotWasDeletedIsStillRefusedAsPointClosed() throws Exception {
        Created point = create(fixedBody(NAME));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        String donor = eligibleDonor();
        // The close as a whole, not yet committed: the point is CLOSED and the free slot is deleted.
        try (Connection closing = dataSource.getConnection()) {
            closing.setAutoCommit(false);
            execute(closing, "UPDATE donation_point SET status = 'CLOSED', version = version + 1 WHERE id = ?",
                    point.id());
            execute(closing, "DELETE FROM slot WHERE id = ?", slot);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                // The booking read the slot before the close committed, then waits for the share lock of the point.
                Future<Reply> booking = pool.submit(() -> reply(book(donor, slot, key())));
                awaitABackendWaitingForALockIn("FROM donation_point WHERE id%FOR SHARE");
                closing.commit();

                Reply reply = booking.get(120, TimeUnit.SECONDS);
                assertThat(reply.status()).as(reply.body()).isEqualTo(422);
                assertThat(reply.problem()).isEqualTo("point-closed");
            } finally {
                pool.shutdownNow();
                closing.rollback();
            }
        }
        assertThat(appointmentRows()).isZero();
    }

    @Test
    void aBookingThatCommittedBeforeTheCloseIsCancelledByIt() throws Exception {
        Created point = create(fixedBody(NAME));
        UUID slot = slotId(point, TODAY.plusDays(2), "14:00");
        UUID donorId = UUID.randomUUID();
        UUID appointment = UUID.randomUUID();
        // What a booking does, written by hand and not committed yet: the point is read FOR SHARE, the place counted,
        // the appointment inserted. The close has to wait for it, and then finds the appointment.
        try (Connection booking = dataSource.getConnection()) {
            booking.setAutoCommit(false);
            execute(booking, "SELECT id FROM donation_point WHERE id = ? FOR SHARE", point.id());
            execute(booking, "UPDATE slot SET booked = booked + 1 WHERE id = ?", slot);
            execute(booking, "INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                            + "idempotency_key, version) SELECT ?, ?, s.id, s.point_id, s.starts_at, ?::date, "
                            + "'BOOKED', ?, 0 FROM slot s WHERE s.id = ?",
                    appointment, donorId, TODAY.plusDays(2).toString(), key(), slot);
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<Reply> closing = pool.submit(() -> reply(close(point)));
                awaitABackendWaitingForALockIn("UPDATE donation_point SET"); // the close waits for the share lock
                booking.commit();

                assertThat(closing.get(120, TimeUnit.SECONDS).status()).isEqualTo(200);
            } finally {
                pool.shutdownNow();
                booking.rollback();
            }
        }

        Map<String, Object> row = appointmentRow(appointment);
        assertThat(row.get("status")).isEqualTo("CANCELLED");
        assertThat(row.get("cancel_reason")).isEqualTo("POINT_CLOSED");
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(1);
        assertThat(bookedAppointmentsOf(point)).isZero();
    }

    @Test
    void bookingsAndTheCloseStartedAtTheSameInstantNeverLeaveABookedAppointmentOnTheClosedPoint() throws Exception {
        int accepted = 0;
        int refused = 0;
        for (int round = 0; round < 4; round++) {
            Created point = create(fixedBody(NAME));
            List<UUID> slots = new ArrayList<>();
            for (int day = 1; day <= 4; day++) {
                slots.add(slotId(point, TODAY.plusDays(day), "14:00")); // 4 places each
            }
            // One place per slot is taken beforehand, so the close cannot delete any of these slots: a booking that
            // arrives after it finds the row and is refused as point-closed (never as "slot not found").
            for (UUID slot : slots) {
                bookOk(eligibleDonor(), slot);
            }
            List<Callable<Reply>> tasks = new ArrayList<>();
            for (int i = 0; i < 12; i++) {
                String donor = eligibleDonor();
                UUID slot = slots.get(i % 4);
                tasks.add(() -> reply(book(donor, slot, key())));
            }
            tasks.add(() -> reply(close(point)));

            List<Reply> replies = runTogether(tasks);

            Reply closing = replies.get(12);
            assertThat(closing.status()).as("round %d: the close", round).isEqualTo(200);
            long created = replies.subList(0, 12).stream().filter(r -> r.status() == 201).count();
            long pointClosed = replies.subList(0, 12).stream()
                    .filter(r -> r.status() == 422 && "point-closed".equals(r.problem())).count();
            assertThat(created + pointClosed)
                    .as("round %d: every booking was accepted or refused as point-closed", round).isEqualTo(12);
            assertThat(bookedAppointmentsOf(point)).as("round %d: nothing BOOKED on a closed point", round).isZero();
            assertThat(jdbc.sql("SELECT count(*) FROM appointment WHERE point_id = ? AND status = 'CANCELLED' "
                            + "AND cancel_reason = 'POINT_CLOSED'").param(point.id()).query(Long.class).single())
                    .as("round %d: each accepted booking was cancelled by the close", round).isEqualTo(created + 4);
            assertThat(eventsOfPoint(point, BOOKED)).as("round %d: one booked event per booking", round)
                    .isEqualTo(created + 4);
            assertThat(eventsOfPoint(point, CANCELLED)).as("round %d: one cancelled event per booking", round)
                    .isEqualTo(created + 4);
            assertThat(slotCount(point.id())).as("round %d: the referenced slots are kept", round).isEqualTo(4);
            accepted += created;
            refused += pointClosed;
        }
        // Which side wins each race is the database's business; what is asserted above holds for both outcomes.
        assertThat(accepted + refused).isEqualTo(4 * 12);
    }

    // --- a reschedule or cancel racing the close (opposite lock order, ADR-048) ------------------------------------

    @Test
    void aDeadlockWithARequestThatLocksTheAppointmentFirstIsRetriedAndTheCloseStillCancels() throws Exception {
        Created point = create(fixedBody(NAME));
        Booking booking = bookOne(point, 2, "14:00");
        double retriesBefore = meters.counter("yawar.appointments.tx.retries").count();
        try (Connection other = dataSource.getConnection()) {
            other.setAutoCommit(false);
            // What cancel and reschedule do first: lock the appointment row.
            execute(other, "SELECT id FROM appointment WHERE id = ? FOR UPDATE", booking.appointment());
            ExecutorService pool = Executors.newSingleThreadExecutor();
            try {
                Future<Reply> closing = pool.submit(() -> reply(close(point)));
                // The close updated the point row and now waits for the appointment row held above ...
                awaitABackendWaitingForALockIn("FROM appointment WHERE point_id%FOR UPDATE");
                // ... and this asks for the point row next (cancel and reschedule read it FOR SHARE): a deadlock.
                // The close is the one that waits longer, so it is the victim; the statement below then succeeds.
                execute(other, "SELECT id FROM donation_point WHERE id = ? FOR SHARE", point.id());
                other.commit();

                Reply reply = closing.get(120, TimeUnit.SECONDS);
                assertThat(reply.status()).as("the close is run again and succeeds").isEqualTo(200);
            } finally {
                pool.shutdownNow();
                other.rollback();
            }
        }

        assertThat(meters.counter("yawar.appointments.tx.retries").count())
                .as("the deadlock was resolved by a retry of the close").isGreaterThan(retriesBefore);
        assertThat(appointmentRow(booking.appointment()).get("cancel_reason")).isEqualTo("POINT_CLOSED");
        assertThat(eventsOfPoint(point, CANCELLED)).isEqualTo(1);
    }

    @Test
    void aRescheduleAndTheCloseStartedAtTheSameInstantEndConsistently() throws Exception {
        int moved = 0;
        int cancelled = 0;
        for (int round = 0; round < 6; round++) {
            Created closing = create(fixedBody(NAME + " A"));
            Created staying = create(fixedBody(NAME + " B"));
            UUID from = slotId(closing, TODAY.plusDays(2), "14:00");
            UUID to = slotId(staying, TODAY.plusDays(2), "15:00");
            String donor = eligibleDonor();
            Reply booked = reply(book(donor, from, key()));
            UUID appointment = UUID.fromString(booked.appointmentId());

            List<Reply> replies = runTogether(List.of(
                    () -> reply(reschedule(donor, appointment, to, booked.etag())),
                    () -> reply(close(closing))));

            Reply reschedule = replies.get(0);
            assertThat(replies.get(1).status()).as("round %d: the close", round).isEqualTo(200);
            Map<String, Object> row = appointmentRow(appointment);
            List<Map<String, Object>> events = events(appointment);
            if (reschedule.status() == 200) {
                // The move committed first; the close then found nothing of this donor at its point.
                assertThat(row.get("status")).as("round %d", round).isEqualTo("BOOKED");
                assertThat(row.get("point_id")).as("round %d", round).isEqualTo(staying.id());
                assertThat(events).extracting(e -> e.get("event_type")).as("round %d", round)
                        .containsExactlyInAnyOrder(BOOKED, CANCELLED, BOOKED);
                // the pair of the move has no defined order: find the cancellation by content
                assertThat(events).filteredOn(e -> CANCELLED.equals(e.get("event_type")))
                        .singleElement().satisfies(e -> {
                            assertThat(e.get("reason")).isEqualTo("RESCHEDULED");
                            assertThat(e.get("slot")).isEqualTo(from.toString());
                        });
                moved++;
            } else {
                // The close committed first and cancelled the appointment (version 1): the reschedule, which still
                // holds the version it read, is refused as stale.
                assertThat(reschedule.status()).as("round %d: %s", round, reschedule.body()).isEqualTo(412);
                assertThat(row.get("status")).as("round %d", round).isEqualTo("CANCELLED");
                assertThat(row.get("cancel_reason")).as("round %d", round).isEqualTo("POINT_CLOSED");
                assertThat(events).extracting(e -> e.get("event_type")).as("round %d", round)
                        .containsExactly(BOOKED, CANCELLED);
                assertThat(events.get(1).get("reason")).isEqualTo("POINT_CLOSED");
                cancelled++;
            }
            assertThat(bookedAppointmentsOf(closing)).as("round %d", round).isZero();
        }
        assertThat(moved + cancelled).isEqualTo(6);
    }

    // --- helpers ------------------------------------------------------------------------------------------------

    private static void execute(Connection connection, String sql, Object... params) throws Exception {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < params.length; i++) {
                statement.setObject(i + 1, params[i]);
            }
            statement.execute();
        }
    }

    /**
     * A backend running a statement that matches {@code statementLike} (a SQL LIKE fragment) is blocked on a lock
     * ({@code wait_event_type = 'Lock'}): the request started by the test has reached exactly the row the test holds.
     * Other waiters of the cluster do not count, so the test cannot go on too early, and a race test cannot pass
     * because nothing was waiting.
     */
    private void awaitABackendWaitingForALockIn(String statementLike) {
        await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(10)).until(
                () -> jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                                + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' AND query LIKE ?")
                        .param("%" + statementLike + "%").query(Long.class).single() > 0);
    }
}
