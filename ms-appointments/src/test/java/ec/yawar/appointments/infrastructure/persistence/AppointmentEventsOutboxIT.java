package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Slot;
import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.concurrent.Callable;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The events of booking, cancelling and rescheduling go to the transactional outbox in the same transaction as the
 * state change (ADR-048): exactly one row per real change, none for a replay, a repeat or a refusal, none when the
 * transaction does not commit. The rows are read from the {@code outbox} table (the relay may already have published
 * them: that does not matter here), always by appointment id because other tests leave rows behind.
 *
 * <p>Lives in this package to share the Spring context of the other booking ITs (no new context).
 */
class AppointmentEventsOutboxIT extends AbstractBookingIT {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String BOOKED = "appointments.appointment.booked";
    private static final String CANCELLED = "appointments.appointment.cancelled";

    @Autowired AppointmentEvents events;
    @Autowired PlatformTransactionManager transactionManager;

    /** One outbox row of an appointment. */
    record Row(String eventType, String routingKey, String exchange, String aggregateId, long version, JsonNode payload,
            OffsetDateTime createdAt) {
        String reason() {
            return payload.has("reason") ? payload.get("reason").asString() : null;
        }
    }

    List<Row> rows(AppointmentId id) {
        return jdbc.sql("SELECT event_type, routing_key, exchange, aggregate_id, aggregate_version, payload::text, "
                        + "created_at FROM outbox WHERE aggregate_id = ? ORDER BY created_at")
                .param(id.toString())
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getString(3), rs.getString(4),
                        rs.getLong(5), JSON.readTree(rs.getString(6)), rs.getObject(7, OffsetDateTime.class)))
                .list();
    }

    /** Rows of the donor's appointments whatever their id, by the donorId inside the payload. */
    long rowsOfDonor(DonorId donor, String eventType) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE event_type = ? AND payload->>'donorId' = ?")
                .params(eventType, donor.toString()).query(Long.class).single();
    }

    long rowsOfSlot(Slot slot, String eventType) {
        return jdbc.sql("SELECT count(*) FROM outbox WHERE event_type = ? AND payload->>'slotId' = ?")
                .params(eventType, slot.id().toString()).query(Long.class).single();
    }

    // --- booking ------------------------------------------------------------------------------------------------

    @Test
    void aBookingWritesOneBookedRowWithIdentifiersTimeAndPlace() {
        Slot slot = slot(0, 2);
        String user = donor();

        Appointment appointment = booking.book(user, slot.id(), key());

        List<Row> rows = rows(appointment.getId());
        assertThat(rows).hasSize(1);
        Row row = rows.get(0);
        assertThat(row.eventType()).isEqualTo(BOOKED);
        assertThat(row.routingKey()).isEqualTo(BOOKED);
        assertThat(row.exchange()).isEqualTo("yawar.events");
        assertThat(row.version()).isZero();
        assertThat(row.payload().propertyNames()).containsExactlyInAnyOrder("appointmentId", "donorId", "slotId",
                "pointId", "date", "startsAt", "pointName", "pointAddress");
        assertThat(row.payload().get("startsAt").asString()).isEqualTo(slot.startsAt().toString());
        assertThat(row.payload().get("pointName").asString()).isEqualTo(point.getName());
        assertThat(row.payload().get("pointAddress").asString()).isEqualTo(point.getAddress());
        assertThat(row.payload().get("appointmentId").asString()).isEqualTo(appointment.getId().toString());
        assertThat(row.payload().get("donorId").asString()).isEqualTo(donorId(user).toString());
        assertThat(row.payload().get("slotId").asString()).isEqualTo(slot.id().toString());
        assertThat(row.payload().get("pointId").asString()).isEqualTo(point.getId().toString());
        assertThat(row.payload().get("date").asString()).isEqualTo(DAY0.toString());
        // The Keycloak subject of the caller is personal data: it never reaches the outbox.
        assertThat(jdbc.sql("SELECT count(*) FROM outbox WHERE payload::text LIKE ? OR trace_context::text LIKE ?")
                .params("%" + user + "%", "%" + user + "%").query(Long.class).single()).isZero();
    }

    @Test
    void aReplayOfTheSameKeyPublishesNothingNew() {
        Slot slot = slot(0, 2);
        String user = donor();
        String key = key();

        Appointment first = booking.book(user, slot.id(), key);
        Appointment replay = booking.book(user, slot.id(), key);

        assertThat(replay.getId()).isEqualTo(first.getId());
        assertThat(rows(first.getId())).hasSize(1);
    }

    @Test
    void twentyParallelRepeatsOfOneRequestPublishExactlyOneBooked() throws Exception {
        Slot slot = slot(0, 1);
        String user = donor();
        String key = key();
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            tasks.add(() -> booking.book(user, slot.id(), key));
        }

        Map<String, Integer> outcomes = runTogether(tasks);

        assertThat(outcomes).containsExactly(Map.entry("OK", 20));
        assertThat(rowsOfSlot(slot, BOOKED)).isEqualTo(1);
        assertThat(rowsOfDonor(donorId(user), BOOKED)).isEqualTo(1);
    }

    @Test
    void fiftyDonorsOnFivePlacesPublishExactlyFiveBookedAndTheRefusedPublishNothing() throws Exception {
        Slot slot = slot(0, 5);
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 50; i++) {
            String user = donor();
            tasks.add(() -> booking.book(user, slot.id(), key()));
        }

        Map<String, Integer> outcomes = runTogether(tasks);

        assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(Map.of("OK", 5, "SlotFullException", 45));
        assertThat(rowsOfSlot(slot, BOOKED)).isEqualTo(5);
        assertThat(rowsOfSlot(slot, CANCELLED)).isZero();
    }

    @Test
    void aBookingRefusedBecauseTheDonorIsAlreadyBookedPublishesNothingForTheSecondSlot() {
        Slot a = slot(0, 2);
        Slot b = slot(24, 2);
        String user = donor();
        booking.book(user, a.id(), key());

        assertThatThrownBy(() -> booking.book(user, b.id(), key()))
                .isInstanceOf(ec.yawar.appointments.domain.AlreadyBookedException.class);

        assertThat(rowsOfSlot(a, BOOKED)).isEqualTo(1);
        assertThat(rowsOfSlot(b, BOOKED)).isZero();
        assertThat(rowsOfDonor(donorId(user), BOOKED)).isEqualTo(1);
    }

    // --- cancelling ---------------------------------------------------------------------------------------------

    @Test
    void cancellingPublishesOneCancelledAndRepeatsPublishNothing() {
        Slot slot = slot(0, 2);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());

        booking.cancel(user, appointment.getId());
        booking.cancel(user, appointment.getId());
        booking.cancel(user, appointment.getId());

        List<Row> rows = rows(appointment.getId());
        assertThat(rows).extracting(Row::eventType).containsExactly(BOOKED, CANCELLED);
        Row cancelled = rows.get(1);
        assertThat(cancelled.reason()).isEqualTo("DONOR");
        assertThat(cancelled.version()).isEqualTo(1);
        assertThat(cancelled.payload().propertyNames()).containsExactlyInAnyOrder("appointmentId", "donorId",
                "slotId", "pointId", "date", "reason");
        assertThat(cancelled.payload().get("slotId").asString()).isEqualTo(slot.id().toString());
    }

    @Test
    void tenParallelCancelsOfTheSameAppointmentPublishExactlyOneCancelled() throws Exception {
        Slot slot = slot(0, 2);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            tasks.add(() -> booking.cancel(user, appointment.getId()));
        }

        assertThat(runTogether(tasks)).containsExactly(Map.entry("OK", 10));

        assertThat(rows(appointment.getId())).extracting(Row::eventType).containsExactly(BOOKED, CANCELLED);
    }

    @Test
    void cancellingAStartedSlotIsRefusedAndPublishesNothing() {
        Slot started = slotAt(java.time.Instant.parse("2020-01-10T13:00:00Z"), 2);
        String user = donor();
        Appointment appointment = bookedBeforeItStarted(user, started);

        assertThatThrownBy(() -> booking.cancel(user, appointment.getId()))
                .isInstanceOf(ec.yawar.appointments.domain.SlotInPastException.class);

        assertThat(rows(appointment.getId())).isEmpty();
    }

    // --- rescheduling -------------------------------------------------------------------------------------------

    @Test
    void reschedulingPublishesCancelledForTheFreedPlaceAndBookedForTheNewOneOfTheSameAppointment() {
        Slot from = slot(0, 2);
        Slot to = slot(24, 2);
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());

        booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion());

        List<Row> rows = rows(appointment.getId());
        // The two rows of one transaction have no defined order (and the wire gives none either): identify by content.
        assertThat(rows).extracting(Row::eventType).containsExactlyInAnyOrder(BOOKED, CANCELLED, BOOKED);
        Row freed = only(rows, CANCELLED, from);
        Row taken = only(rows, BOOKED, to);
        assertThat(freed.reason()).isEqualTo("RESCHEDULED");
        assertThat(freed.payload().get("date").asString()).isEqualTo(DAY0.toString());
        assertThat(taken.payload().get("date").asString()).isEqualTo(DAY0.plusDays(1).toString());
        assertThat(taken.payload().propertyNames()).contains("startsAt", "pointName", "pointAddress");
        assertThat(taken.payload().get("startsAt").asString()).isEqualTo(to.startsAt().toString());
        assertThat(taken.payload().get("pointName").asString()).isEqualTo(point.getName());
        assertThat(taken.payload().get("pointAddress").asString()).isEqualTo(point.getAddress());
        assertThat(freed.payload().propertyNames()).as("the place that was left keeps its fields")
                .containsExactlyInAnyOrder("appointmentId", "donorId", "slotId", "pointId", "date", "reason");
        assertThat(taken.payload().get("appointmentId").asString()).isEqualTo(appointment.getId().toString());
        assertThat(freed.payload().get("appointmentId").asString()).isEqualTo(appointment.getId().toString());
        // One version bump, one fact: both rows carry the version the appointment has after the move.
        assertThat(freed.version()).isEqualTo(1);
        assertThat(taken.version()).isEqualTo(1);
        // The first booking was another transaction: that order is determined.
        assertThat(rows.get(0).createdAt()).isBefore(freed.createdAt()).isBefore(taken.createdAt());
        assertThat(rows.get(0).eventType()).isEqualTo(BOOKED);
        assertThat(rows.get(0).payload().get("slotId").asString()).isEqualTo(from.id().toString());
    }

    private static Row only(List<Row> rows, String eventType, Slot slot) {
        List<Row> found = rows.stream().filter(r -> r.eventType().equals(eventType)
                && r.payload().get("slotId").asString().equals(slot.id().toString())).toList();
        assertThat(found).hasSize(1);
        return found.get(0);
    }

    @Test
    void tenParallelReschedulesWithTheSameVersionPublishExactlyOnePair() throws Exception {
        Slot from = slot(0, 2);
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());
        List<Callable<?>> tasks = new ArrayList<>();
        for (int i = 1; i <= 10; i++) {
            Slot target = slot(24 * i, 2);
            tasks.add(() -> booking.reschedule(user, appointment.getId(), target.id(), appointment.getVersion()));
        }

        Map<String, Integer> outcomes = runTogether(tasks);

        assertThat(outcomes).containsExactlyInAnyOrderEntriesOf(
                Map.of("OK", 1, "StaleAppointmentVersionException", 9));
        assertThat(rows(appointment.getId())).extracting(Row::eventType)
                .containsExactlyInAnyOrder(BOOKED, CANCELLED, BOOKED);
    }

    @Test
    void aRescheduleToTheCurrentSlotOrAFullSlotOrWithAStaleVersionPublishesNothing() {
        Slot from = slot(0, 2);
        Slot full = slot(24, 1);
        booking.book(donor(), full.id(), key());
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());

        booking.reschedule(user, appointment.getId(), from.id(), appointment.getVersion());
        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), full.id(), appointment.getVersion()))
                .isInstanceOf(ec.yawar.appointments.domain.SlotFullException.class);
        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), from.id(), 99))
                .isInstanceOf(ec.yawar.appointments.application.port.out.AppointmentRepository
                        .StaleAppointmentVersionException.class);

        assertThat(rows(appointment.getId())).extracting(Row::eventType).containsExactly(BOOKED);
    }

    // --- atomicity ----------------------------------------------------------------------------------------------

    @Test
    void theEventsJoinTheCallersTransactionAndNeverGoOutsideOne() {
        Slot slot = slot(0, 2);
        Appointment appointment = Appointment.book(donorId(donor()), slot);

        assertThatThrownBy(() -> events.booked(appointment)).isInstanceOf(IllegalStateException.class);
        assertThat(rows(appointment.getId())).isEmpty();

        TransactionTemplate template = new TransactionTemplate(transactionManager);
        assertThatThrownBy(() -> template.executeWithoutResult(status -> {
            events.booked(appointment);
            throw new IllegalStateException("rolled back");
        })).hasMessage("rolled back");
        assertThat(rows(appointment.getId())).isEmpty();
    }

    /**
     * A constraint trigger that fails at COMMIT, after the whole use case ran (appointment written, slot counted,
     * outbox rows appended): the commit fails and nothing remains, neither the appointment nor its event.
     */
    @Test
    void whenTheCommitFailsNeitherTheBookingNorItsEventRemains() {
        Slot slot = slot(0, 2);
        String user = donor();
        failAtCommitOn("INSERT");
        try {
            assertThatThrownBy(() -> booking.book(user, slot.id(), key())).isInstanceOf(RuntimeException.class)
                    .hasStackTraceContaining("boom at commit");
        } finally {
            dropFailAtCommit();
        }

        assertThat(rowsOfDonor(donorId(user), BOOKED)).isZero();
        assertThat(rowsOfSlot(slot, BOOKED)).isZero();
        assertThat(booked(slot)).isZero();
    }

    @Test
    void whenTheCommitFailsTheReschedulePairIsRolledBackTogether() {
        Slot from = slot(0, 2);
        Slot to = slot(24, 2);
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());
        failAtCommitOn("UPDATE");
        try {
            assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion()))
                    .hasStackTraceContaining("boom at commit");
        } finally {
            dropFailAtCommit();
        }

        assertThat(rows(appointment.getId())).extracting(Row::eventType).containsExactly(BOOKED);
        assertThat(booked(from)).isEqualTo(1);
        assertThat(booked(to)).isZero();
    }

    private void failAtCommitOn(String operation) {
        jdbc.sql("CREATE FUNCTION it_fail_at_commit() RETURNS trigger LANGUAGE plpgsql AS $$ BEGIN "
                + "RAISE EXCEPTION 'boom at commit'; END $$").update();
        jdbc.sql("CREATE CONSTRAINT TRIGGER it_fail_at_commit AFTER " + operation + " ON appointment "
                + "DEFERRABLE INITIALLY DEFERRED FOR EACH ROW EXECUTE FUNCTION it_fail_at_commit()").update();
    }

    private void dropFailAtCommit() {
        jdbc.sql("DROP TRIGGER IF EXISTS it_fail_at_commit ON appointment").update();
        jdbc.sql("DROP FUNCTION IF EXISTS it_fail_at_commit()").update();
    }

    // --- helpers ------------------------------------------------------------------------------------------------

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
}
