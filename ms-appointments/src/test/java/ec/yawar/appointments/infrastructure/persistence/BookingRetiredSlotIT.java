package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ec.yawar.appointments.application.PointData;
import ec.yawar.appointments.application.PointData.ScheduleData;
import ec.yawar.appointments.application.UpdatePointUseCase;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotFullException;
import ec.yawar.appointments.infrastructure.scheduling.SlotGenerationJob;
import java.sql.Connection;
import java.sql.Statement;
import java.time.DayOfWeek;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;

/**
 * Point edits that drop a slot which still has bookings: the slot is retired (not listed, no new place, its
 * appointments honoured). The service clock is fixed at 2090-06-10, so generated slots do not depend on the wall
 * clock; the SQL still compares with the database {@code now()}.
 */
@Import(FixedClockTestConfig.class) // the same configuration as BookingRulesIT: one cached context
class BookingRetiredSlotIT extends AbstractBookingIT {

    /** Key of the advisory lock the race test holds; the test-only trigger below waits for it. */
    private static final long GATE = 7_000_239L;

    @Autowired UpdatePointUseCase updatePoint;
    @Autowired SlotGenerationJob job;
    @Autowired DataSource dataSource;

    private static PointData schedule(int fromHour, int toHour) {
        List<ScheduleData> days = Arrays.stream(DayOfWeek.values())
                .map(d -> new ScheduleData(d, LocalTime.of(fromHour, 0), LocalTime.of(toHour, 0), 60, 3)).toList();
        return new PointData(null, "Booking point", "Av. Colombia", -0.2, -78.5, null, null, days);
    }

    private void edit(PointData data) {
        updatePoint.execute(point.getId(), version -> true, data, false);
    }

    /** The slot the generator created at that start, found through the public listing. */
    private Slot generatedSlotAt(Instant startsAt) {
        return slots.findFree(point.getId(), startsAt, startsAt.plusSeconds(1)).getFirst();
    }

    /** Mornings 08:00-12:00 generated, a donor booked 08:00 of day 0, then the schedule moved to the afternoon. */
    private record RetiredScenario(Slot retired, String holder, Appointment held) {
    }

    private RetiredScenario morningSlotWithABookingThenScheduleMovesToTheAfternoon() {
        edit(schedule(8, 12));
        Slot morning = generatedSlotAt(T0);
        String holder = donor();
        Appointment held = booking.book(holder, morning.id(), key());
        edit(schedule(14, 18));
        return new RetiredScenario(morning, holder, held);
    }

    @Test
    void aBookedSlotTheNewScheduleNoLongerProducesIsRetiredNotListedAndNotBookable() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();

        assertThat(retired(s.retired())).isTrue();
        assertThat(booked(s.retired())).isEqualTo(1);
        Instant dayEnd = T0.plusSeconds(86400);
        assertThat(slots.findFree(point.getId(), T0, dayEnd)).extracting(Slot::id).doesNotContain(s.retired().id())
                .isNotEmpty(); // the afternoon slots are there
        assertThat(slots.findFreeForPoints(List.of(point.getId()), T0, dayEnd).get(point.getId()))
                .extracting(Slot::id).doesNotContain(s.retired().id());
        // A new donor cannot take a place although booked (1) < capacity (3).
        assertThatThrownBy(() -> booking.book(donor(), s.retired().id(), key())).isInstanceOf(SlotFullException.class);
        assertThat(booked(s.retired())).isEqualTo(1);
    }

    @Test
    void anAppointmentOnARetiredSlotIsStillHonouredAndCanBeCancelled() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();

        Appointment cancelled = booking.cancel(s.holder(), s.held().getId());

        assertThat(cancelled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(booked(s.retired())).isZero();
        assertThat(appointments.findById(s.held().getId()).orElseThrow().getStatus())
                .isEqualTo(AppointmentStatus.CANCELLED);
    }

    @Test
    void anAppointmentOnARetiredSlotCanBeMovedOutOfIt() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();
        Slot afternoon = generatedSlotAt(T0.plusSeconds(6 * 3600)); // 14:00 local

        Appointment moved = booking.reschedule(s.holder(), s.held().getId(), afternoon.id(), s.held().getVersion());

        assertThat(moved.getSlotId()).isEqualTo(afternoon.id());
        assertThat(booked(s.retired())).isZero();
        assertThat(booked(afternoon)).isEqualTo(1);
    }

    @Test
    void aRescheduleIntoARetiredSlotIsRefusedAsFull() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();
        Slot afternoon = generatedSlotAt(T0.plusSeconds(6 * 3600));
        String user = donor();
        Appointment appointment = booking.book(user, afternoon.id(), key());

        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), s.retired().id(),
                appointment.getVersion())).isInstanceOf(SlotFullException.class);

        assertThat(appointments.findById(appointment.getId()).orElseThrow().getSlotId()).isEqualTo(afternoon.id());
        assertThat(booked(afternoon)).isEqualTo(1);
        assertThat(booked(s.retired())).isEqualTo(1);
    }

    @Test
    void aLaterEditThatProducesTheSlotAgainBringsItBack() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();
        assertThat(retired(s.retired())).isTrue();

        edit(schedule(8, 12));

        assertThat(retired(s.retired())).isFalse();
        assertThat(slots.findFree(point.getId(), T0, T0.plusSeconds(1))).extracting(Slot::id)
                .containsExactly(s.retired().id());
        assertThat(booking.book(donor(), s.retired().id(), key()).getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(booked(s.retired())).isEqualTo(2);
    }

    @Test
    void aSlotWithoutBookingsIsDeletedByTheEditNotRetired() {
        edit(schedule(8, 12));
        Slot free = generatedSlotAt(T0);

        edit(schedule(14, 18));

        assertThat(slots.findById(free.id())).isEmpty();
    }

    @Test
    void aRetiredSlotWhoseLastAppointmentIsCancelledIsKeptByTheNextEditAndStaysRetired() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();
        booking.cancel(s.holder(), s.held().getId());
        assertThat(slots.findById(s.retired().id())).isPresent(); // retired and empty
        assertThat(booked(s.retired())).isZero();

        edit(schedule(14, 18));

        // The cancelled appointment still references the slot, so the edit does not delete it (the appointment keeps
        // its slotId); it stays retired, so it is still not offered.
        assertThat(slots.findById(s.retired().id())).isPresent();
        assertThat(retired(s.retired())).isTrue();
        assertThat(slots.findFree(point.getId(), T0, T0.plusSeconds(86400))).extracting(Slot::id)
                .doesNotContain(s.retired().id());
        Appointment stored = appointments.findById(s.held().getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(stored.getSlotId()).isEqualTo(s.retired().id());
    }

    @Test
    void aFreeSlotWithOnlyACancelledAppointmentThatTheScheduleNoLongerProducesIsRetiredNotOffered() {
        edit(schedule(8, 12));
        Slot slot = generatedSlotAt(T0);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());
        booking.cancel(user, appointment.getId());
        assertThat(booked(slot)).isZero();

        edit(schedule(14, 18));

        assertThat(slots.findById(slot.id())).isPresent();
        assertThat(retired(slot)).isTrue();
        assertThat(slots.findFree(point.getId(), T0, T0.plusSeconds(86400))).extracting(Slot::id)
                .doesNotContain(slot.id());
        assertThatThrownBy(() -> booking.book(donor(), slot.id(), key())).isInstanceOf(SlotFullException.class);
    }

    @Test
    void theGenerationJobNeitherUnretiresNorDuplicatesARetiredSlot() {
        RetiredScenario s = morningSlotWithABookingThenScheduleMovesToTheAfternoon();
        // Also a slot the schedule does produce, retired by hand: the job must not clear that mark either.
        Slot afternoon = generatedSlotAt(T0.plusSeconds(6 * 3600));
        booking.book(donor(), afternoon.id(), key());
        jdbc.sql("UPDATE slot SET retired = true WHERE id = ?").param(afternoon.id().value()).update();
        long rowsBefore = jdbc.sql("SELECT count(*) FROM slot").query(Long.class).single();
        long versionBefore = jdbc.sql("SELECT version FROM slot WHERE id = ?").param(s.retired().id().value())
                .query(Long.class).single();

        assertThat(job.run().inserted()).isZero();
        assertThat(job.run().inserted()).isZero();

        assertThat(retired(s.retired())).isTrue();
        assertThat(retired(afternoon)).isTrue();
        assertThat(booked(s.retired())).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM slot").query(Long.class).single()).isEqualTo(rowsBefore);
        assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE point_id = ? AND starts_at = ?")
                .params(point.getId().value(), s.retired().startsAt().atOffset(ZoneOffset.UTC)).query(Long.class)
                .single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT version FROM slot WHERE id = ?").param(s.retired().id().value())
                .query(Long.class).single()).isEqualTo(versionBefore);
    }

    @Test
    void aPastSlotIsLeftAloneByAnEditWhetherOrNotItIsRetired() {
        edit(schedule(8, 12));
        Slot pastRetired = slotAt(Instant.parse("2000-01-01T13:00:00Z"), 3);
        Slot pastActive = slotAt(Instant.parse("2000-01-02T13:00:00Z"), 3);
        bookedBeforeItStarted(donor(), pastRetired);
        bookedBeforeItStarted(donor(), pastActive);
        jdbc.sql("UPDATE slot SET retired = true WHERE id = ?").param(pastRetired.id().value()).update();
        long retiredVersion = version(pastRetired);
        long activeVersion = version(pastActive);

        edit(schedule(14, 18)); // neither past slot is produced any more

        assertThat(retired(pastRetired)).isTrue();
        assertThat(retired(pastActive)).isFalse();
        assertThat(booked(pastRetired)).isEqualTo(1);
        assertThat(booked(pastActive)).isEqualTo(1);
        assertThat(version(pastRetired)).isEqualTo(retiredVersion);
        assertThat(version(pastActive)).isEqualTo(activeVersion);
    }

    private long version(Slot s) {
        return jdbc.sql("SELECT version FROM slot WHERE id = ?").param(s.id().value()).query(Long.class).single();
    }

    /**
     * A cancel racing a point edit, made deterministic. A test-only trigger parks every release of a place (booked goes
     * down) on an advisory lock the test holds, after the UPDATE and before the commit, so the cancel is "in flight"
     * while the edit runs. Whatever the lock order, after both commit the freed slot must be either deleted (the edit
     * saw it free) or retired (the edit saw the booking): never free, not retired and outside the schedule, which
     * would leave it bookable. Without the point lock in cancel, the edit skips the slot in its DELETE (booked is 1 in
     * its snapshot) and then finds booked = 0 in its UPDATE after waiting for the cancel.
     */
    @Test
    void aCancelRacingAPointEditNeverLeavesAFreeUnretiredSlotOutsideTheSchedule() throws Exception {
        RetiredScenario scenario = bookedMorningSlot();
        jdbc.sql("CREATE OR REPLACE FUNCTION test_release_gate() RETURNS trigger LANGUAGE plpgsql AS "
                + "'BEGIN PERFORM pg_advisory_xact_lock(" + GATE + "); RETURN NEW; END'").update();
        jdbc.sql("CREATE TRIGGER test_release_gate AFTER UPDATE ON slot FOR EACH ROW "
                + "WHEN (OLD.booked > NEW.booked) EXECUTE FUNCTION test_release_gate()").update();
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try (Connection gate = dataSource.getConnection(); Statement st = gate.createStatement()) {
            st.execute("SELECT pg_advisory_lock(" + GATE + ")");
            Future<?> cancel = pool.submit(() -> booking.cancel(scenario.holder(), scenario.held().getId()));
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20))
                    .until(() -> waitingBackends("advisory") == 1);

            Future<?> edit = pool.submit(() -> edit(schedule(14, 18)));
            // The edit queues behind the in-flight cancel: on the point row with the fix, on the slot row without it.
            await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20))
                    .until(() -> waitingBackends(null) == 2);
            assertThat(cancel.isDone()).isFalse();
            assertThat(edit.isDone()).isFalse();

            st.execute("SELECT pg_advisory_unlock(" + GATE + ")");
            cancel.get(60, TimeUnit.SECONDS);
            edit.get(60, TimeUnit.SECONDS);
        } finally {
            pool.shutdownNow();
            jdbc.sql("DROP TRIGGER IF EXISTS test_release_gate ON slot").update();
            jdbc.sql("DROP FUNCTION IF EXISTS test_release_gate()").update();
        }

        assertThat(jdbc.sql("SELECT count(*) FROM slot WHERE point_id = ? AND booked = 0 AND NOT retired "
                        + "AND (starts_at AT TIME ZONE 'America/Guayaquil')::time < TIME '14:00'")
                .param(point.getId().value()).query(Long.class).single())
                .as("free, un-retired slots left outside the schedule (bookable although nobody offers them)")
                .isZero();
        assertThat(appointments.findById(scenario.held().getId()).orElseThrow().getStatus())
                .isEqualTo(AppointmentStatus.CANCELLED);
    }

    private RetiredScenario bookedMorningSlot() {
        edit(schedule(8, 12));
        Slot morning = generatedSlotAt(T0);
        String holder = donor();
        return new RetiredScenario(morning, holder, booking.book(holder, morning.id(), key()));
    }

    /** Backends of this database waiting for a lock (of the given wait event, or any). */
    private long waitingBackends(String waitEvent) {
        return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' "
                        + "AND (?::text IS NULL OR wait_event = ?)")
                .params(waitEvent, waitEvent).query(Long.class).single();
    }
}
