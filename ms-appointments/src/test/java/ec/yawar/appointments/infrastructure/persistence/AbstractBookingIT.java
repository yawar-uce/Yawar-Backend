package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;

import ec.yawar.appointments.application.BookingService;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.test.context.TestPropertySource;

/**
 * Base of the booking integration tests: real PostgreSQL, one saved point and helpers to create slots and donors.
 *
 * <p>Slots start in 2090 because the SQL compares with the database {@code now()}: the suite never depends on the
 * wall clock. The pool and lock waits are longer than in production (2 s each) so that 50 parallel transactions on a
 * slow CI runner queue instead of timing out; the behaviour under test does not depend on those limits.
 */
@TestPropertySource(properties = {
        "spring.datasource.hikari.connection-timeout=30000",
        "spring.datasource.hikari.data-source-properties.options=-c statement_timeout=60000 -c lock_timeout=30000"})
abstract class AbstractBookingIT extends AbstractPersistenceIT {

    /** 08:00 on 2090-06-14 in Guayaquil (UTC-5). */
    static final Instant T0 = Instant.parse("2090-06-14T13:00:00Z");
    static final LocalDate DAY0 = LocalDate.of(2090, 6, 14);

    @Autowired BookingService booking;
    @Autowired AppointmentRepository appointments;
    @Autowired EligibilityRepository eligibilities;
    @Autowired SlotRepository slots;
    @Autowired DonationPointRepository points;
    @Autowired MeterRegistry meters;

    DonationPoint point;

    @BeforeEach
    void savePoint() {
        point = points.save(fixedPoint("Booking point"));
    }

    /**
     * The invariant of every booking test, concurrent or not: for every slot, {@code booked} equals the number of its
     * appointments that are not cancelled. A leaked or lost place shows up here whatever the test was about.
     */
    @AfterEach
    void bookedMatchesTheAppointmentsOfEverySlot() {
        List<String> broken = jdbc.sql("SELECT s.id || ' booked=' || s.booked || ' appointments=' || count(a.id) "
                        + "FROM slot s LEFT JOIN appointment a ON a.slot_id = s.id "
                        + "AND a.status IN ('BOOKED', 'COMPLETED', 'NO_SHOW') "
                        + "GROUP BY s.id, s.booked HAVING s.booked <> count(a.id)")
                .query(String.class).list();
        assertThat(broken).as("slots whose booked count differs from their non-cancelled appointments").isEmpty();
    }

    /** A slot {@code hoursAfter} hours after 08:00 of day 0, saved. */
    Slot slot(int hoursAfter, int capacity) {
        return slotAt(T0.plusSeconds(3600L * hoursAfter), capacity);
    }

    Slot slotAt(Instant startsAt, int capacity) {
        Slot s = Slot.open(new SlotId(UUID.randomUUID()), point.getId(), startsAt, capacity);
        slots.saveAllIfAbsent(List.of(s));
        return s;
    }

    /**
     * An appointment of the donor on a slot that has already started: booking refuses such slots, so the rows are
     * written directly, the way they would have been before the slot started.
     */
    Appointment bookedBeforeItStarted(String userId, Slot startedSlot) {
        Appointment appointment = Appointment.book(donorId(userId), startedSlot);
        jdbc.sql("INSERT INTO appointment (id, donor_id, slot_id, point_id, starts_at, date, status, "
                        + "idempotency_key, version) VALUES (?, ?, ?, ?, ?, ?, 'BOOKED', ?, 0)")
                .params(appointment.getId().value(), appointment.getDonorId().value(), startedSlot.id().value(),
                        point.getId().value(), startedSlot.startsAt().atOffset(ZoneOffset.UTC), appointment.getDate(),
                        key())
                .update();
        jdbc.sql("UPDATE slot SET booked = booked + 1 WHERE id = ?").param(startedSlot.id().value()).update();
        return appointment;
    }

    /** An eligible donor (as ms-donors would have announced); returns its Keycloak subject. */
    String donor() {
        return donor(true, null);
    }

    String donor(boolean eligible, LocalDate nextEligibleDate) {
        String userId = UUID.randomUUID().toString();
        eligibilities.upsertIfNewer(new Eligibility(new DonorId(UUID.randomUUID()), userId, eligible,
                nextEligibleDate, true, 1));
        return userId;
    }

    DonorId donorId(String userId) {
        return eligibilities.findByUserId(userId).orElseThrow().donorId();
    }

    static String key() {
        return UUID.randomUUID().toString();
    }

    int booked(Slot s) {
        return jdbc.sql("SELECT booked FROM slot WHERE id = ?").param(s.id().value()).query(Integer.class).single();
    }

    long bookedAppointments(Slot s) {
        return jdbc.sql("SELECT count(*) FROM appointment WHERE slot_id = ? AND status = 'BOOKED'")
                .param(s.id().value()).query(Long.class).single();
    }

    boolean retired(Slot s) {
        return jdbc.sql("SELECT retired FROM slot WHERE id = ?").param(s.id().value()).query(Boolean.class).single();
    }

    double retries() {
        return meters.counter("yawar.appointments.tx.retries").count();
    }
}
