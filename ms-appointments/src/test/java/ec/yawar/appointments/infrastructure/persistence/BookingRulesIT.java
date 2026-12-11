package ec.yawar.appointments.infrastructure.persistence;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ec.yawar.appointments.application.AppointmentNotFoundException;
import ec.yawar.appointments.application.SlotNotFoundException;
import ec.yawar.appointments.application.port.out.AppointmentRepository.StaleAppointmentVersionException;
import ec.yawar.appointments.domain.AlreadyBookedException;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentNotBookableStateException;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonorNotReadyException;
import ec.yawar.appointments.domain.IdempotencyKeyReusedException;
import ec.yawar.appointments.domain.NotEligibleException;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotFullException;
import ec.yawar.appointments.domain.SlotId;
import ec.yawar.appointments.domain.SlotInPastException;
import java.sql.Connection;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import javax.sql.DataSource;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Booking, cancel and reschedule rules on a real PostgreSQL, one operation at a time (the races are in the other IT).
 * The service clock is fixed at 2090-06-10 (four days before day 0), so generated slots, eligibility dates and the
 * "slot has started" rule do not depend on the wall clock; the SQL still compares with the database {@code now()}.
 */
@Import(FixedClockTestConfig.class) // shared with BookingRetiredSlotIT: one cached Spring context
class BookingRulesIT extends AbstractBookingIT {

    @Autowired PlatformTransactionManager transactionManager;
    @Autowired DataSource dataSource;

    // Sc1
    @Test
    void bookingAFreeSlotCreatesTheAppointmentAndTakesOnePlace() {
        Slot slot = slot(0, 2);
        String user = donor();

        Appointment appointment = booking.book(user, slot.id(), key());

        assertThat(appointment.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(appointment.getDate()).isEqualTo(DAY0);
        assertThat(booked(slot)).isEqualTo(1);
        Appointment stored = appointments.findById(appointment.getId()).orElseThrow();
        assertThat(stored).usingRecursiveComparison().isEqualTo(appointment);
        assertThat(slots.findById(slot.id()).orElseThrow().free()).isEqualTo(1);
    }

    // Sc3: eligibility comes from the local projection and the rejection carries the date.
    @Test
    void tooSoonSinceLastDonationIsRejectedWithTheDateAndTakesNoPlace() {
        Slot early = slot(0, 2);
        Slot later = slot(24 * 20, 2);
        LocalDate from = DAY0.plusDays(10);
        String user = donor(false, from);

        assertThatThrownBy(() -> booking.book(user, early.id(), key())).isInstanceOf(NotEligibleException.class)
                .satisfies(e -> assertThat(((NotEligibleException) e).nextEligibleDate()).isEqualTo(from));
        assertThat(booked(early)).isZero();

        // From that date on the same donor can book.
        assertThat(booking.book(user, later.id(), key()).getStatus()).isEqualTo(AppointmentStatus.BOOKED);
    }

    @Test
    void aDeferredDonorWhoseDateHasPassedStillCannotBook() {
        Slot slot = slot(0, 2);
        String user = donor(false, DAY0.minusDays(30)); // eligible = false; the date is before today (2090-06-10)

        assertThatThrownBy(() -> booking.book(user, slot.id(), key())).isInstanceOf(NotEligibleException.class)
                .satisfies(e -> assertThat(((NotEligibleException) e).nextEligibleDate()).isNull());
        assertThat(booked(slot)).isZero();
    }

    @Test
    void anEligibleDonorBooksWhateverTheDateSays() {
        Slot slot = slot(0, 2);
        String user = donor(true, DAY0.plusDays(60));

        assertThat(booking.book(user, slot.id(), key()).getStatus()).isEqualTo(AppointmentStatus.BOOKED);
    }

    @Test
    void aCallerWithoutProjectionRowIsNotReadyYet() {
        Slot slot = slot(0, 2);

        assertThatThrownBy(() -> booking.book(UUID.randomUUID().toString(), slot.id(), key()))
                .isInstanceOf(DonorNotReadyException.class);
        assertThat(booked(slot)).isZero();
    }

    @Test
    void unknownFullPastAndClosedSlotsAreToldApart() {
        Slot full = slot(0, 1);
        booking.book(donor(), full.id(), key());
        Slot past = Slot.open(new SlotId(UUID.randomUUID()), point.getId(), Instant.parse("2000-01-01T13:00:00Z"), 2);
        slots.saveAllIfAbsent(List.of(past));
        Slot onClosedPoint = slot(48, 2);
        String user = donor();

        assertThatThrownBy(() -> booking.book(user, new SlotId(UUID.randomUUID()), key()))
                .isInstanceOf(SlotNotFoundException.class);
        assertThatThrownBy(() -> booking.book(user, full.id(), key())).isInstanceOf(SlotFullException.class);
        assertThatThrownBy(() -> booking.book(user, past.id(), key())).isInstanceOf(SlotInPastException.class);
        jdbc.sql("UPDATE donation_point SET status = 'CLOSED' WHERE id = ?").param(point.getId().value()).update();
        assertThatThrownBy(() -> booking.book(user, onClosedPoint.id(), key()))
                .isInstanceOf(PointClosedException.class);
        assertThat(booked(onClosedPoint)).isZero();
        assertThat(booked(past)).isZero();
        assertThat(booked(full)).isEqualTo(1);
    }

    // RN-02
    @Test
    void aDonorCannotHoldTwoSlotsTheSameDayAndTheRejectedAttemptTakesNoPlace() {
        Slot morning = slot(0, 3);
        Slot noon = slot(2, 3);
        String user = donor();
        booking.book(user, morning.id(), key());

        assertThatThrownBy(() -> booking.book(user, noon.id(), key())).isInstanceOf(AlreadyBookedException.class);

        assertThat(booked(morning)).isEqualTo(1);
        assertThat(booked(noon)).isZero(); // the place taken before the unique violation was rolled back
    }

    @Test
    void aDonorWithAnActiveAppointmentCannotBookAnotherDayEither() {
        Slot today = slot(0, 3);
        Slot nextWeek = slot(24 * 7, 3);
        String user = donor();
        booking.book(user, today.id(), key());

        assertThatThrownBy(() -> booking.book(user, nextWeek.id(), key())).isInstanceOf(AlreadyBookedException.class);
        assertThat(booked(nextWeek)).isZero();
    }

    @Test
    void afterCancellingTheDonorCanBookAgainTheSameDay() {
        Slot morning = slot(0, 3);
        Slot noon = slot(2, 3);
        String user = donor();
        Appointment first = booking.book(user, morning.id(), key());

        booking.cancel(user, first.getId());
        Appointment second = booking.book(user, noon.id(), key());

        assertThat(second.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(booked(morning)).isZero();
        assertThat(booked(noon)).isEqualTo(1);
    }

    @Test
    void theSameIdempotencyKeyAndSlotReturnsTheStoredAppointmentAndTakesNothingMore() {
        Slot slot = slot(0, 3);
        String user = donor();
        String key = key();

        Appointment first = booking.book(user, slot.id(), key);
        Appointment again = booking.book(user, slot.id(), key);

        assertThat(again).usingRecursiveComparison().isEqualTo(first);
        assertThat(booked(slot)).isEqualTo(1);
    }

    @Test
    void theSameKeyForAnotherSlotIsRefusedAndTakesNothing() {
        Slot slot = slot(0, 3);
        Slot other = slot(24, 3);
        String user = donor();
        String key = key();
        booking.book(user, slot.id(), key);

        assertThatThrownBy(() -> booking.book(user, other.id(), key)).isInstanceOf(IdempotencyKeyReusedException.class)
                .satisfies(e -> assertThat(((IdempotencyKeyReusedException) e).code())
                        .isEqualTo("idempotency-key-reused"));

        assertThat(booked(slot)).isEqualTo(1);
        assertThat(booked(other)).isZero();
        assertThat(jdbc.sql("SELECT count(*) FROM appointment").query(Long.class).single()).isEqualTo(1);
    }

    @Test
    void theSameKeyOfAnotherDonorIsAnotherRequest() {
        Slot slot = slot(0, 3);
        String key = key();

        Appointment a = booking.book(donor(), slot.id(), key);
        Appointment b = booking.book(donor(), slot.id(), key);

        assertThat(a.getId()).isNotEqualTo(b.getId());
        assertThat(booked(slot)).isEqualTo(2);
    }

    // Sc4
    @Test
    void cancelFreesThePlaceAndIsIdempotent() {
        Slot slot = slot(0, 1);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());

        Appointment cancelled = booking.cancel(user, appointment.getId());
        Appointment again = booking.cancel(user, appointment.getId());

        assertThat(cancelled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(cancelled.getCancelReason()).isEqualTo(CancelReason.DONOR);
        assertThat(again.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(booked(slot)).isZero();
        // The freed place can be booked by someone else.
        assertThat(booking.book(donor(), slot.id(), key()).getStatus()).isEqualTo(AppointmentStatus.BOOKED);
    }

    // T01: another donor's appointment cannot be told from a missing one, and its row is never locked by a stranger.
    @Test
    void aForeignOrUnknownAppointmentIsNotFoundForCancelAndRescheduleAlike() {
        Slot slot = slot(0, 2);
        Slot other = slot(24, 2);
        Appointment appointment = booking.book(donor(), slot.id(), key());
        String stranger = donor();
        AppointmentId missing = new AppointmentId(UUID.randomUUID());

        assertThatThrownBy(() -> booking.cancel(stranger, appointment.getId()))
                .isInstanceOf(AppointmentNotFoundException.class);
        assertThatThrownBy(() -> booking.reschedule(stranger, appointment.getId(), other.id(), 0))
                .isInstanceOf(AppointmentNotFoundException.class);
        assertThatThrownBy(() -> booking.cancel(UUID.randomUUID().toString(), appointment.getId()))
                .isInstanceOf(AppointmentNotFoundException.class); // a caller without a donor row
        assertThatThrownBy(() -> booking.cancel(stranger, missing)).isInstanceOf(AppointmentNotFoundException.class);
        assertThat(booked(slot)).isEqualTo(1);
        assertThat(booked(other)).isZero();
    }

    @Test
    void aStrangerDoesNotWaitForTheLockOfAnotherDonorsAppointment() throws Exception {
        Slot slot = slot(0, 2);
        Appointment appointment = booking.book(donor(), slot.id(), key());
        String stranger = donor();
        try (Connection holder = dataSource.getConnection()) {
            holder.setAutoCommit(false);
            try (Statement st = holder.createStatement()) {
                // Someone else (the owner, a close) holds the appointment row for the whole test.
                st.execute("SELECT 1 FROM appointment WHERE id = '" + appointment.getId().value() + "' FOR UPDATE");

                // The stranger's lookup filters on donor_id, so it matches nothing, does not queue, and is not found.
                assertThatThrownBy(() -> booking.cancel(stranger, appointment.getId()))
                        .isInstanceOf(AppointmentNotFoundException.class);
            } finally {
                holder.rollback();
            }
        }
    }

    // A slot that has started is a no-show, not something to undo (YAW-240 marks them NO_SHOW).
    @Test
    void cancelAndRescheduleOfAnAppointmentWhoseSlotHasStartedAreRejected() {
        Slot started = slotAt(Instant.parse("2000-01-01T13:00:00Z"), 2);
        Slot future = slot(24, 2);
        String user = donor();
        Appointment appointment = bookedBeforeItStarted(user, started);

        assertThatThrownBy(() -> booking.cancel(user, appointment.getId())).isInstanceOf(SlotInPastException.class);
        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), future.id(), appointment.getVersion()))
                .isInstanceOf(SlotInPastException.class);

        Appointment stored = appointments.findById(appointment.getId()).orElseThrow();
        assertThat(stored.getStatus()).isEqualTo(AppointmentStatus.BOOKED);
        assertThat(stored.getSlotId()).isEqualTo(started.id());
        assertThat(stored.getVersion()).isEqualTo(appointment.getVersion());
        assertThat(booked(started)).isEqualTo(1);
        assertThat(booked(future)).isZero();
    }

    // The database clock decides, not the service clock (fixed at 2090 here, so it thinks every real slot started).
    @Test
    void startedIsDecidedByTheDatabaseClockSoASlotStillAheadOfItCanBeCancelledAndMoved() {
        Slot tomorrow = slotAt(Instant.now().plusSeconds(86400), 2);
        Slot later = slotAt(Instant.now().plusSeconds(2 * 86400), 2);
        String user = donor();
        Appointment appointment = booking.book(user, tomorrow.id(), key());

        Appointment moved = booking.reschedule(user, appointment.getId(), later.id(), appointment.getVersion());
        Appointment cancelled = booking.cancel(user, moved.getId());

        assertThat(cancelled.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(booked(tomorrow)).isZero();
        assertThat(booked(later)).isZero();
    }

    // RN-02 counts local days: 20:00 of day 0 in Guayaquil is already day 1 in UTC.
    @Test
    void theOneAppointmentPerDayRuleCountsLocalDaysNotUtcDays() {
        Slot eveningDay0 = slotAt(Instant.parse("2090-06-15T01:00:00Z"), 2); // 20:00 local on day 0, UTC date day 1
        Slot morningDay0 = slotAt(Instant.parse("2090-06-14T14:00:00Z"), 2); // 09:00 local on day 0, UTC date day 0
        Slot nightDay1 = slotAt(Instant.parse("2090-06-15T06:00:00Z"), 2); // 01:00 local on day 1, UTC date day 1
        String user = donor();
        Appointment first = booking.book(user, eveningDay0.id(), key());
        assertThat(first.getDate()).isEqualTo(DAY0);
        assertThat(jdbc.sql("SELECT date FROM appointment WHERE id = ?").param(first.getId().value())
                .query(LocalDate.class).single()).isEqualTo(DAY0);
        // The first one stays on record without being active, so only the one-per-day index can refuse the others.
        jdbc.sql("UPDATE appointment SET status = 'NO_SHOW' WHERE id = ?").param(first.getId().value()).update();

        // Same local day, other UTC day: refused.
        assertThatThrownBy(() -> booking.book(user, morningDay0.id(), key()))
                .isInstanceOf(AlreadyBookedException.class);
        // Other local day, same UTC day as the first one: allowed.
        Appointment second = booking.book(user, nightDay1.id(), key());

        assertThat(second.getDate()).isEqualTo(DAY0.plusDays(1));
        assertThat(booked(morningDay0)).isZero();
    }

    @Test
    void aBookingInsideACallersTransactionCommitsOnItsOwn() {
        Slot slot = slot(0, 2);
        String user = donor();

        // Every attempt of the service is a fresh transaction: the caller's rollback does not take the booking along.
        new TransactionTemplate(transactionManager).executeWithoutResult(status -> {
            booking.book(user, slot.id(), key());
            status.setRollbackOnly();
        });

        assertThat(booked(slot)).isEqualTo(1);
        assertThat(bookedAppointments(slot)).isEqualTo(1);
    }

    @Test
    void rescheduleFreesTheOldPlaceAndTakesTheNewOneInOneStep() {
        Slot from = slot(0, 1);
        Slot to = slot(24, 1);
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());

        Appointment moved = booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion());

        assertThat(moved.getId()).isEqualTo(appointment.getId());
        assertThat(moved.getSlotId()).isEqualTo(to.id());
        assertThat(moved.getDate()).isEqualTo(DAY0.plusDays(1));
        assertThat(moved.getVersion()).isEqualTo(appointment.getVersion() + 1);
        assertThat(booked(from)).isZero();
        assertThat(booked(to)).isEqualTo(1);
        assertThat(appointments.findById(moved.getId()).orElseThrow()).usingRecursiveComparison().isEqualTo(moved);
        // The old place is bookable again.
        assertThat(booking.book(donor(), from.id(), key()).getStatus()).isEqualTo(AppointmentStatus.BOOKED);
    }

    @Test
    void rescheduleIntoAFullSlotChangesNothing() {
        Slot from = slot(0, 2);
        Slot full = slot(24, 1);
        booking.book(donor(), full.id(), key());
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());

        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), full.id(), appointment.getVersion()))
                .isInstanceOf(SlotFullException.class);

        assertThat(booked(from)).isEqualTo(1);
        assertThat(booked(full)).isEqualTo(1);
        assertThat(appointments.findById(appointment.getId()).orElseThrow().getSlotId()).isEqualTo(from.id());
    }

    @Test
    void rescheduleChecksVersionStateAndEligibilityOfTheNewDate() {
        Slot from = slot(0, 2);
        Slot to = slot(24, 2);
        Slot farAway = slot(24 * 30, 2);
        String user = donor();
        Appointment appointment = booking.book(user, from.id(), key());

        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion() + 5))
                .isInstanceOf(StaleAppointmentVersionException.class);

        // The projection now says: not before day 20. A move to day 1 is refused, a move to day 30 is allowed.
        eligibilities.upsertIfNewer(new ec.yawar.appointments.domain.Eligibility(donorId(user), user, false,
                DAY0.plusDays(20), true, 2));
        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), to.id(), appointment.getVersion()))
                .isInstanceOf(NotEligibleException.class);
        assertThat(booked(from)).isEqualTo(1);
        Appointment moved = booking.reschedule(user, appointment.getId(), farAway.id(), appointment.getVersion());
        assertThat(moved.getSlotId()).isEqualTo(farAway.id());

        booking.cancel(user, appointment.getId());
        assertThatThrownBy(() -> booking.reschedule(user, appointment.getId(), to.id(), moved.getVersion() + 1))
                .isInstanceOf(AppointmentNotBookableStateException.class);
    }

    @Test
    void reschedulingToTheSameSlotChangesNothing() {
        Slot slot = slot(0, 2);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());

        Appointment same = booking.reschedule(user, appointment.getId(), slot.id(), appointment.getVersion());

        assertThat(same.getVersion()).isEqualTo(appointment.getVersion());
        assertThat(booked(slot)).isEqualTo(1);
    }

    @Test
    void aFreeFutureSlotOfCancelledAppointmentsIsKeptSoTheAppointmentKeepsItsSlot() {
        Slot slot = slot(0, 2);
        Slot unused = slot(1, 2);
        String user = donor();
        Appointment appointment = booking.book(user, slot.id(), key());
        booking.cancel(user, appointment.getId());

        int deleted = slots.deleteFreeFutureNotIn(point.getId(), T0.minusSeconds(3600), List.of());

        assertThat(deleted).as("only the slot nobody ever booked").isEqualTo(1);
        assertThat(slots.findById(unused.id())).isEmpty();
        assertThat(slots.findById(slot.id())).isPresent();
        Appointment stored = appointments.findById(appointment.getId()).orElseThrow();
        assertThat(stored.getSlotId()).isEqualTo(slot.id());
        assertThat(stored.getPointId()).isEqualTo(point.getId());
        assertThat(stored.getStartsAt()).isEqualTo(slot.startsAt());
        assertThat(stored.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
    }

    @Test
    void aSlotWithABookedAppointmentCannotBeDeletedNotEvenByHand() {
        Slot slot = slot(0, 2);
        booking.book(donor(), slot.id(), key());

        assertThat(slots.deleteFreeFutureNotIn(point.getId(), T0.minusSeconds(3600), List.of())).isZero();
        assertThatThrownBy(() -> jdbc.sql("DELETE FROM slot WHERE id = ?").param(slot.id().value()).update())
                .isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void theSchemaItselfRefusesOverbooking() {
        Slot slot = slot(0, 1);

        assertThatThrownBy(() -> jdbc.sql("UPDATE slot SET booked = 2 WHERE id = ?").param(slot.id().value())
                .update()).isInstanceOf(DataIntegrityViolationException.class);
    }
}
