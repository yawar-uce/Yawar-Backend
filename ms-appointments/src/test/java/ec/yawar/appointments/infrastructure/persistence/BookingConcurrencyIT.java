package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.Slot;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Concurrency of booking against a real PostgreSQL (YAW-239 Sc2, P6). Every worker starts at the same instant
 * (barrier); no sleeps decide the outcome, only the database does. After every test the base class checks the
 * invariant: for each slot, {@code booked} equals its non-cancelled appointments.
 */
class BookingConcurrencyIT extends AbstractBookingIT {

    private static final int DONORS = 50;

    @Autowired DataSource dataSource;
    @Autowired SlotReservation reservation;
    @Autowired PlatformTransactionManager transactionManager;

    /** Runs the tasks at the same instant and returns how many ended with each outcome (exception class or OK). */
    private Map<String, Integer> runTogether(List<Callable<?>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        try {
            CyclicBarrier start = new CyclicBarrier(tasks.size());
            List<Future<String>> futures = new ArrayList<>();
            for (Callable<?> task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await(60, TimeUnit.SECONDS);
                    try {
                        task.call();
                        return "OK";
                    } catch (Exception e) {
                        return e.getClass().getSimpleName();
                    }
                }));
            }
            Map<String, Integer> outcomes = new TreeMap<>();
            for (Future<String> f : futures) {
                outcomes.merge(f.get(120, TimeUnit.SECONDS), 1, Integer::sum);
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Callable<?>> bookings(Slot slot, int donors) {
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < donors; i++) {
            String user = donor();
            tasks.add(() -> booking.book(user, slot.id(), key()));
        }
        return tasks;
    }

    @Test
    void fiftyDonorsOnTheLastPlaceOnlyOneWins() throws Exception {
        Slot slot = slot(0, 1);

        Map<String, Integer> outcomes = runTogether(bookings(slot, DONORS));

        assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 1, "SlotFullException", DONORS - 1));
        assertThat(booked(slot)).isEqualTo(1);
        assertThat(bookedAppointments(slot)).isEqualTo(1);
    }

    @Test
    void fiftyDonorsOnFivePlacesExactlyFiveWin() throws Exception {
        Slot slot = slot(0, 5);

        Map<String, Integer> outcomes = runTogether(bookings(slot, DONORS));

        assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 5, "SlotFullException", DONORS - 5));
        assertThat(booked(slot)).isEqualTo(5);
        assertThat(bookedAppointments(slot)).isEqualTo(5);
    }

    @Test
    void oneDonorBookingTwoSlotsAtOnceGetsOneAndTheOtherPlaceIsGivenBack() throws Exception {
        Slot a = slot(0, 3);
        Slot b = slot(24, 3);
        String user = donor();

        Map<String, Integer> outcomes = runTogether(List.of(
                () -> booking.book(user, a.id(), key()),
                () -> booking.book(user, b.id(), key())));

        assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 1, "AlreadyBookedException", 1));
        assertThat(booked(a) + booked(b)).isEqualTo(1);
        assertThat(bookedAppointments(a) + bookedAppointments(b)).isEqualTo(1);
    }

    @Test
    void parallelRetriesOfTheSameRequestCreateOneAppointment() throws Exception {
        Slot slot = slot(0, 5);
        String user = donor();
        String key = key();
        List<Callable<?>> tasks = new ArrayList<>();
        List<UUID> ids = java.util.Collections.synchronizedList(new ArrayList<>());
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> ids.add(booking.book(user, slot.id(), key).getId().value()));
        }

        Map<String, Integer> outcomes = runTogether(tasks);

        assertThat(outcomes).containsExactly(Map.entry("OK", 10));
        assertThat(ids).hasSize(10).containsOnly(ids.get(0));
        assertThat(booked(slot)).isEqualTo(1);
        assertThat(bookedAppointments(slot)).isEqualTo(1);
    }

    // The retry waits for the first request on the idempotency lock, not on the slot row: it must find the stored
    // appointment, not a slot that the first request just filled.
    @Test
    void parallelRetriesOfTheSameRequestForTheLastPlaceAllGetTheSameAppointment() throws Exception {
        for (int round = 0; round < 5; round++) {
            Slot last = slot(24 * 2 + round, 1);
            String user = donor();
            String key = key();
            List<UUID> ids = java.util.Collections.synchronizedList(new ArrayList<>());
            List<Callable<?>> tasks = new ArrayList<>();
            for (int i = 0; i < 10; i++) {
                tasks.add(() -> ids.add(booking.book(user, last.id(), key).getId().value()));
            }

            Map<String, Integer> outcomes = runTogether(tasks);

            assertThat(outcomes).as("round %d", round).containsExactly(Map.entry("OK", 10));
            assertThat(ids).hasSize(10).containsOnly(ids.get(0));
            assertThat(booked(last)).isEqualTo(1);
            assertThat(bookedAppointments(last)).isEqualTo(1);
        }
    }

    @Test
    void parallelDoubleCancelFreesThePlaceExactlyOnce() throws Exception {
        Slot slot = slot(0, 3);
        String user = donor();
        Appointment mine = booking.book(user, slot.id(), key());
        booking.book(donor(), slot.id(), key()); // another donor keeps a place: booked is 2
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> booking.cancel(user, mine.getId()));
        }

        Map<String, Integer> outcomes = runTogether(tasks);

        assertThat(outcomes).containsExactly(Map.entry("OK", 20));
        assertThat(booked(slot)).isEqualTo(1);
        assertThat(appointments.findById(mine.getId()).orElseThrow().getStatus())
                .isEqualTo(AppointmentStatus.CANCELLED);
    }

    @Test
    void oppositeReschedulesInParallelNeitherDeadlockNorLosePlaces() throws Exception {
        Slot s1 = slot(0, 2);
        Slot s2 = slot(24, 2);
        String d1 = donor();
        String d2 = donor();
        Appointment a1 = booking.book(d1, s1.id(), key());
        Appointment a2 = booking.book(d2, s2.id(), key());
        double retriesBefore = retries();

        // Each round the two donors swap slots at the same instant; both orders of lock acquisition are exercised.
        for (int round = 0; round < 25; round++) {
            Slot to1 = round % 2 == 0 ? s2 : s1;
            Slot to2 = round % 2 == 0 ? s1 : s2;
            long v1 = appointments.findById(a1.getId()).orElseThrow().getVersion();
            long v2 = appointments.findById(a2.getId()).orElseThrow().getVersion();

            Map<String, Integer> outcomes = runTogether(List.of(
                    () -> booking.reschedule(d1, a1.getId(), to1.id(), v1),
                    () -> booking.reschedule(d2, a2.getId(), to2.id(), v2)));

            assertThat(outcomes).as("round %d", round).containsExactly(Map.entry("OK", 2));
        }

        assertThat(booked(s1)).isEqualTo(1);
        assertThat(booked(s2)).isEqualTo(1);
        // A deadlock would be retried by the service and so stay invisible: the retry counter must not have moved.
        assertThat(retries()).isEqualTo(retriesBefore);
    }

    @Test
    void bookingWhileThePointIsBeingClosedWaitsAndThenFailsAsClosed() throws Exception {
        Slot slot = slot(0, 3);
        String user = donor();
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection closer = dataSource.getConnection()) {
            closer.setAutoCommit(false);
            try (Statement st = closer.createStatement()) {
                // The close has started: it holds the point row.
                st.execute("SELECT 1 FROM donation_point WHERE id = '" + point.getId().value() + "' FOR UPDATE");

                Future<Appointment> attempt = pool.submit(() -> booking.book(user, slot.id(), key()));

                // The booking must be blocked on the point row, not finished.
                await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20)).until(this::someoneWaitsForTheLockOnThePoint);
                assertThat(attempt.isDone()).isFalse();

                st.execute("UPDATE donation_point SET status = 'CLOSED' WHERE id = '" + point.getId().value() + "'");
                closer.commit();

                try {
                    attempt.get(60, TimeUnit.SECONDS);
                    org.junit.jupiter.api.Assertions.fail("the booking must fail: the point was closed first");
                } catch (java.util.concurrent.ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(PointClosedException.class);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(booked(slot)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isZero();
    }

    @Test
    void reschedulingIntoTheLastPlaceWhileOthersBookItGivesItToExactlyOne() throws Exception {
        for (int round = 0; round < 10; round++) {
            Slot from = slot(24 * 2 + round, 2);
            Slot last = slot(24 * 5 + round, 1);
            String mover = donor();
            Appointment mine = booking.book(mover, from.id(), key());
            List<Callable<?>> tasks = new ArrayList<>(bookings(last, 5));
            tasks.add(() -> booking.reschedule(mover, mine.getId(), last.id(), mine.getVersion()));

            Map<String, Integer> outcomes = runTogether(tasks);

            assertThat(outcomes).as("round %d", round)
                    .containsExactlyInAnyOrderEntriesOf(Map.of("OK", 1, "SlotFullException", 5));
            assertThat(booked(last)).isEqualTo(1);
            // Either the mover got the place (and left the old slot) or nothing changed for it.
            boolean moved = appointments.findById(mine.getId()).orElseThrow().getSlotId().equals(last.id());
            assertThat(booked(from)).isEqualTo(moved ? 0 : 1);
        }
    }

    @Test
    void cancelAndRescheduleRacingOnTheSameAppointmentEndCancelledWithNoPlaceKept() throws Exception {
        for (int round = 0; round < 10; round++) {
            Slot from = slot(24 * 2 + round, 2);
            Slot to = slot(24 * 5 + round, 2);
            String user = donor();
            Appointment mine = booking.book(user, from.id(), key());

            Map<String, Integer> outcomes = runTogether(List.of(
                    () -> booking.cancel(user, mine.getId()),
                    () -> booking.reschedule(user, mine.getId(), to.id(), mine.getVersion())));

            // The cancel always works; the move works only when it ran first, otherwise it sees the new version.
            assertThat(outcomes).as("round %d", round).containsKey("OK").doesNotContainKey("DeadlockLoserDataAccessException")
                    .satisfiesAnyOf(
                            o -> assertThat(o).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 2)),
                            o -> assertThat(o).containsExactlyInAnyOrderEntriesOf(
                                    Map.of("OK", 1, "StaleAppointmentVersionException", 1)));
            Appointment stored = appointments.findById(mine.getId()).orElseThrow();
            assertThat(stored.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
            assertThat(booked(from)).isZero();
            assertThat(booked(to)).isZero();
        }
    }

    // The opposite order of the test above: here the booking is the one that already holds the share lock.
    @Test
    void aPointCloseWaitsForABookingThatAlreadyHoldsThePointShareLockAndThenWins() throws Exception {
        Slot slot = slot(0, 3);
        Appointment inProgress = Appointment.book(donorId(donor()), slot);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        AtomicReference<Future<Integer>> close = new AtomicReference<>();
        try {
            new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
                // A booking half way: the place is taken, which also took the share lock of the point.
                assertThat(reservation.reserve(slot.id())).isEqualTo(SlotReservation.Outcome.RESERVED);
                appointments.insert(inProgress, key());
                // The close starts now and needs the point row exclusively.
                close.set(pool.submit(() -> jdbc.sql("UPDATE donation_point SET status = 'CLOSED' WHERE id = ?")
                        .param(point.getId().value()).update()));
                await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20))
                        .until(this::someoneWaitsToUpdateThePoint);
                assertThat(close.get().isDone()).isFalse();
            });

            assertThat(close.get().get(60, TimeUnit.SECONDS)).isEqualTo(1);
        } finally {
            pool.shutdownNow();
        }

        // The booking that was already in progress committed; the point is closed from then on.
        assertThat(jdbc.sql("SELECT status FROM donation_point WHERE id = ?").param(point.getId().value())
                .query(String.class).single()).isEqualTo("CLOSED");
        assertThat(appointments.findById(inProgress.getId()).orElseThrow().getStatus())
                .isEqualTo(AppointmentStatus.BOOKED);
        assertThat(booked(slot)).isEqualTo(1);
        assertThatThrownBy(() -> booking.book(donor(), slot.id(), key()))
                .isInstanceOf(PointClosedException.class);
    }

    @Test
    void theSameKeyOnTwoSlotsInParallelCreatesOneAppointmentAndLeaksNoPlace() throws Exception {
        Slot a = slot(0, 30);
        Slot b = slot(24, 30);
        int rounds = 20;
        for (int round = 0; round < rounds; round++) {
            String user = donor();
            String key = key();

            Map<String, Integer> outcomes = runTogether(List.of(
                    () -> booking.book(user, a.id(), key),
                    () -> booking.book(user, b.id(), key)));

            assertThat(outcomes).as("round %d", round)
                    .containsExactlyInAnyOrderEntriesOf(Map.of("OK", 1, "IdempotencyKeyReusedException", 1));
        }
        // One place per round was kept; the place the losing attempt had taken was given back every time.
        assertThat(booked(a) + booked(b)).isEqualTo(rounds);
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isEqualTo(rounds);
    }

    // The same race made deterministic: the first request is still open when the second takes its place and insert.
    @Test
    void aRepeatOfTheKeyForAnotherSlotThatWaitsForTheFirstRequestGivesItsPlaceBack() throws Exception {
        Slot first = slot(0, 3);
        Slot second = slot(24, 3);
        String user = donor();
        String key = key();
        Appointment inFlight = Appointment.book(donorId(user), first);
        ExecutorService pool = Executors.newSingleThreadExecutor();
        try (Connection firstRequest = dataSource.getConnection()) {
            firstRequest.setAutoCommit(false);
            try (Statement st = firstRequest.createStatement()) {
                st.execute("UPDATE slot SET booked = booked + 1 WHERE id = '" + first.id().value() + "'");
                st.execute("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                        + "idempotency_key, version) VALUES ('" + inFlight.getId().value() + "', '"
                        + inFlight.getDonorId().value() + "', '" + first.id().value() + "', '" + point.getId().value()
                        + "', '" + first.startsAt() + "', '" + DAY0 + "', 'BOOKED', '" + key + "', 0)");

                Future<Appointment> repeat = pool.submit(() -> booking.book(user, second.id(), key));
                // The repeat took the place of the second slot and now waits on the unique key of the first request.
                await().atMost(Duration.ofSeconds(30)).pollInterval(Duration.ofMillis(20))
                        .until(this::someoneWaitsToInsertAnAppointment);
                assertThat(repeat.isDone()).isFalse();
                assertThat(booked(second)).isZero(); // not visible: it is uncommitted

                firstRequest.commit();

                try {
                    repeat.get(60, TimeUnit.SECONDS);
                    org.junit.jupiter.api.Assertions.fail("the key was used for another slot");
                } catch (java.util.concurrent.ExecutionException e) {
                    assertThat(e.getCause()).isInstanceOf(ec.yawar.appointments.domain.IdempotencyKeyReusedException.class);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        assertThat(booked(first)).isEqualTo(1);
        assertThat(booked(second)).isZero(); // the place taken by the repeat was rolled back
        assertThat(bookedAppointments(first)).isEqualTo(1);
    }

    private boolean someoneWaitsToUpdateThePoint() {
        return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' "
                        + "AND query LIKE 'UPDATE donation_point%'")
                .query(Long.class).single() > 0;
    }

    private boolean someoneWaitsToInsertAnAppointment() {
        return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' "
                        + "AND query LIKE 'INSERT INTO appointment%'")
                .query(Long.class).single() > 0;
    }

    private boolean someoneWaitsForTheLockOnThePoint() {
        return jdbc.sql("SELECT count(*) FROM pg_stat_activity WHERE datname = current_database() "
                        + "AND pid <> pg_backend_pid() AND wait_event_type = 'Lock' AND query LIKE '%donation_point%FOR SHARE%'")
                .query(Long.class).single() > 0;
    }
}
