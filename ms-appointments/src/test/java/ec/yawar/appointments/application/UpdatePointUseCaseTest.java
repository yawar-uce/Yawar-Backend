package ec.yawar.appointments.application;

import static ec.yawar.appointments.application.PointUseCaseFixtures.CLOCK;
import static ec.yawar.appointments.application.PointUseCaseFixtures.NOW;
import static ec.yawar.appointments.application.PointUseCaseFixtures.fixedPoint;
import static ec.yawar.appointments.application.PointUseCaseFixtures.mondays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.AppointmentEvents;
import ec.yawar.appointments.application.port.out.AppointmentRepository;
import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.SlotReservation;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.CancelReason;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.DonorId;
import io.micrometer.core.instrument.simple.SimpleMeterRegistry;
import java.sql.SQLException;
import java.time.Instant;
import java.util.UUID;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.transaction.support.TransactionOperations;
import ec.yawar.appointments.domain.PointClosedException;
import ec.yawar.appointments.domain.Location;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.PointSchedule;
import ec.yawar.appointments.domain.PointStatus;
import ec.yawar.appointments.domain.PointType;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotGenerator;
import ec.yawar.appointments.domain.SlotId;
import java.time.DayOfWeek;
import java.time.LocalDate;
import java.time.LocalTime;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.LongPredicate;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class UpdatePointUseCaseTest {

    private static final LongPredicate ANY_VERSION = v -> true;
    /** The persistence adapter reads SQLSTATEs; the application only needs the verdict, so the port is stubbed. */
    private static final TransactionFailureClassifier FAILURES = failure ->
            failure instanceof DeadlockLoserDataAccessException ? TransactionFailureClassifier.Kind.RETRYABLE
                    : TransactionFailureClassifier.Kind.OTHER;

    private final DonationPointRepository points = mock(DonationPointRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final AppointmentRepository appointments = mock(AppointmentRepository.class);
    private final SlotReservation reservation = mock(SlotReservation.class);
    private final AppointmentEvents events = mock(AppointmentEvents.class);
    private final SimpleMeterRegistry meters = new SimpleMeterRegistry();
    private final UpdatePointUseCase useCase = new UpdatePointUseCase(points, slots,
            new SlotGenerator(CLOCK), new FreeSlotWindow(slots, CLOCK, 7), CLOCK, 14, appointments, reservation,
            events, TransactionOperations.withoutTransaction(), TransactionOperations.withoutTransaction(),
            FAILURES, meters);

    private DonationPoint stored() {
        DonationPoint point = fixedPoint();
        when(points.findById(point.getId())).thenReturn(Optional.of(point));
        when(points.save(any())).thenAnswer(i -> i.getArgument(0));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());
        return point;
    }

    private static PointData newData(int capacity) {
        return new PointData(null, "Cruz Roja Norte", "Av. Amazonas", -0.1, -78.4, null, null,
                List.of(new PointData.ScheduleData(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30,
                        capacity)));
    }

    @Test
    void editsThePointThenRegeneratesFreeFutureSlotsAndDeletesTheOnesNoLongerProduced() {
        DonationPoint point = stored();

        PointView view = useCase.execute(point.getId(), ANY_VERSION, newData(6), false);

        ArgumentCaptor<Collection<Slot>> upserted = ArgumentCaptor.captor();
        ArgumentCaptor<Collection<SlotId>> kept = ArgumentCaptor.captor();
        InOrder order = inOrder(points, slots);
        order.verify(points).save(point);
        order.verify(slots).upsertFreeFuture(upserted.capture());
        order.verify(slots).deleteFreeFutureNotIn(eq(point.getId()), eq(NOW), kept.capture());
        // Slots with bookings that the new schedule no longer produces are retired, with the same produced set.
        order.verify(slots).syncRetiredFuture(point.getId(), NOW, kept.getValue());
        assertThat(upserted.getValue()).isNotEmpty().allMatch(s -> s.capacity() == 6);
        assertThat(kept.getValue())
                .containsExactlyInAnyOrderElementsOf(upserted.getValue().stream().map(Slot::id).toList());
        assertThat(view.point().getName()).isEqualTo("Cruz Roja Norte");
    }

    @Test
    void aStaleVersionIsRejectedBeforeAnythingChanges() {
        DonationPoint point = stored();

        assertThatThrownBy(() -> useCase.execute(point.getId(), v -> false, newData(6), false))
                .isInstanceOf(StalePointVersionException.class);

        verify(points, never()).save(any());
        verifyNoMoreInteractions(slots);
    }

    @Test
    void anUnknownPointIsNotFound() {
        PointId id = PointId.newId();
        when(points.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(id, ANY_VERSION, newData(6), false))
                .isInstanceOf(PointNotFoundException.class);
    }

    @Test
    void aBrokenRuleBecomesInvalidPointAndNothingIsSaved() {
        DonationPoint point = stored();
        PointData withWindow = new PointData(null, "A", "B", -0.1, -78.4, java.time.LocalDate.of(2026, 12, 21), null,
                List.of(mondays()));

        assertThatThrownBy(() -> useCase.execute(point.getId(), ANY_VERSION, withWindow, false))
                .isInstanceOf(InvalidPointException.class);

        verify(points, never()).save(any());
    }

    @Test
    void closingMarksThePointClosedAndDeletesEveryFreeFutureSlot() {
        DonationPoint point = stored();

        PointView view = useCase.execute(point.getId(), ANY_VERSION, newData(6), true);

        assertThat(view.point().getStatus()).isEqualTo(PointStatus.CLOSED);
        assertThat(view.freeSlots()).isEmpty();
        verify(slots).upsertFreeFuture(List.of());
        verify(slots).deleteFreeFutureNotIn(point.getId(), NOW, List.of());
        verify(slots).syncRetiredFuture(point.getId(), NOW, List.of()); // every slot with bookings is retired
    }

    private DonationPoint storedDrive() {
        DonationPoint drive = DonationPoint.create(PointType.TEMPORARY, "UCE drive", "Campus",
                new Location(-0.2, -78.5),
                LocalDate.of(2026, 12, 1), LocalDate.of(2026, 12, 21),
                List.of(new PointSchedule(DayOfWeek.MONDAY, LocalTime.of(8, 0), LocalTime.of(12, 0), 30, 4)));
        when(points.findById(drive.getId())).thenReturn(Optional.of(drive));
        when(points.save(any())).thenAnswer(i -> i.getArgument(0));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());
        return drive;
    }

    private static PointData driveData(LocalDate validTo) {
        return new PointData(null, "UCE drive", "Campus", -0.2, -78.5, LocalDate.of(2026, 12, 1), validTo,
                List.of(mondays()));
    }

    @Test
    void editingADriveToEndInThePastIsRefusedAndNothingIsSaved() {
        DonationPoint drive = storedDrive();

        // CLOCK is 2026-12-14 10:00 in Guayaquil.
        assertThatThrownBy(() -> useCase.execute(drive.getId(), ANY_VERSION, driveData(LocalDate.of(2026, 12, 13)),
                false)).isInstanceOf(InvalidPointException.class).hasMessageContaining("in the past");

        verify(points, never()).save(any());
        verifyNoMoreInteractions(slots);
    }

    @Test
    void aDriveEndingTodayCanBeEdited() {
        DonationPoint drive = storedDrive();

        useCase.execute(drive.getId(), ANY_VERSION, driveData(LocalDate.of(2026, 12, 14)), false);

        verify(points).save(drive);
    }

    @Test
    void anExpiredDriveCanStillBeClosed() {
        DonationPoint drive = storedDrive();

        PointView view = useCase.execute(drive.getId(), ANY_VERSION, driveData(LocalDate.of(2026, 12, 3)), true);

        assertThat(view.point().isClosed()).isTrue();
    }

    @Test
    void closingAClosedPointChangesNothingWhateverTheVersion() {
        DonationPoint point = stored();
        point.close();

        PointView view = useCase.execute(point.getId(), v -> false, newData(6), true);

        assertThat(view.point().isClosed()).isTrue();
        verify(points, never()).save(any());
        verifyNoMoreInteractions(slots);
    }

    @Test
    void editingAClosedPointIsRefused() {
        DonationPoint point = stored();
        point.close();

        assertThatThrownBy(() -> useCase.execute(point.getId(), ANY_VERSION, newData(6), false))
                .isInstanceOf(PointClosedException.class);

        verify(points, never()).save(any());
    }

    // --- closing cancels the future appointments (RN-04) ----------------------------------------------------------

    private static final Instant DB_NOW = Instant.parse("2026-12-14T15:00:00Z");

    private Appointment bookedAt(DonationPoint point, Instant startsAt) {
        Slot slot = Slot.open(new SlotId(UUID.randomUUID()), point.getId(), startsAt, 3);
        return Appointment.book(new DonorId(UUID.randomUUID()), slot);
    }

    private static Appointment cancelledCopy(Appointment a) {
        return Appointment.restore(a.getId(), a.getDonorId(), a.getSlotId(), a.getPointId(), a.getStartsAt(),
                AppointmentStatus.CANCELLED, CancelReason.POINT_CLOSED, a.getVersion() + 1);
    }

    @Test
    void closingCancelsEveryFutureBookedAppointmentWithPointClosedAndAnnouncesEachOne() {
        DonationPoint point = stored();
        Appointment first = bookedAt(point, Instant.parse("2026-12-15T14:00:00Z"));
        Appointment second = bookedAt(point, Instant.parse("2026-12-16T14:00:00Z"));
        when(appointments.lockFutureBookedOfPoint(point.getId())).thenReturn(List.of(first, second));
        when(reservation.databaseNow()).thenReturn(DB_NOW);
        when(reservation.release(any())).thenReturn(true);
        Appointment firstWritten = cancelledCopy(first);
        Appointment secondWritten = cancelledCopy(second);
        when(appointments.update(first)).thenReturn(firstWritten);
        when(appointments.update(second)).thenReturn(secondWritten);

        useCase.execute(point.getId(), ANY_VERSION, newData(6), true);

        assertThat(first.getStatus()).isEqualTo(AppointmentStatus.CANCELLED);
        assertThat(first.getCancelReason()).isEqualTo(CancelReason.POINT_CLOSED);
        assertThat(second.getCancelReason()).isEqualTo(CancelReason.POINT_CLOSED);
        InOrder order = inOrder(points, appointments, reservation, events, slots);
        order.verify(points).save(point);
        order.verify(appointments).lockFutureBookedOfPoint(point.getId());
        order.verify(reservation).lockInOrder(List.of(first.getSlotId(), second.getSlotId()));
        order.verify(reservation).release(first.getSlotId());
        order.verify(appointments).update(first);
        order.verify(events).cancelled(firstWritten);
        order.verify(reservation).release(second.getSlotId());
        order.verify(appointments).update(second);
        order.verify(events).cancelled(secondWritten);
        // the emptied slots are deleted after, with the rest of the free future slots
        order.verify(slots).deleteFreeFutureNotIn(point.getId(), NOW, List.of());
    }

    @Test
    void closingAPointWithNoFutureAppointmentsLocksNoSlotAndAnnouncesNothing() {
        DonationPoint point = stored();

        useCase.execute(point.getId(), ANY_VERSION, newData(6), true);

        verify(appointments).lockFutureBookedOfPoint(point.getId());
        verify(reservation, never()).lockInOrder(any());
        verify(reservation, never()).release(any());
        verifyNoMoreInteractions(events);
    }

    @Test
    void anOrdinaryEditNeverTouchesAppointmentsOrEvents() {
        DonationPoint point = stored();

        useCase.execute(point.getId(), ANY_VERSION, newData(6), false);

        verifyNoMoreInteractions(appointments, reservation, events);
    }

    @Test
    void closingAnAlreadyClosedPointCancelsAndAnnouncesNothingAgain() {
        DonationPoint point = stored();
        point.close();

        useCase.execute(point.getId(), v -> false, newData(6), true);

        verifyNoMoreInteractions(appointments, reservation, events);
    }

    @Test
    void aPlaceThatCannotBeGivenBackRollsTheCloseBackInsteadOfHidingIt() {
        DonationPoint point = stored();
        Appointment booked = bookedAt(point, Instant.parse("2026-12-15T14:00:00Z"));
        when(appointments.lockFutureBookedOfPoint(point.getId())).thenReturn(List.of(booked));
        when(reservation.databaseNow()).thenReturn(DB_NOW);
        when(reservation.release(any())).thenReturn(false);

        assertThatThrownBy(() -> useCase.execute(point.getId(), ANY_VERSION, newData(6), true))
                .isInstanceOf(IllegalStateException.class);

        verifyNoMoreInteractions(events);
    }

    // The close takes the point first and the appointments after it: the opposite of cancel and reschedule.
    /** Like {@link #stored}, but every read returns a fresh ACTIVE copy, as a new transaction reads the database. */
    private DonationPoint storedFreshEveryAttempt() {
        DonationPoint template = fixedPoint();
        when(points.findById(template.getId())).thenAnswer(i -> Optional.of(DonationPoint.restore(
                template.getId(), template.getType(), template.getName(), template.getAddress(),
                template.getLocation(), template.getValidFrom(), template.getValidTo(), template.getSchedules(),
                PointStatus.ACTIVE, 0)));
        when(points.save(any())).thenAnswer(i -> i.getArgument(0));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());
        return template;
    }

    @Test
    void aDeadlockWithACancelOrRescheduleRunsTheWholeCloseAgainFromTheStart() {
        DonationPoint point = storedFreshEveryAttempt();
        Appointment booked = bookedAt(point, Instant.parse("2026-12-15T14:00:00Z"));
        Appointment written = cancelledCopy(booked);
        when(appointments.lockFutureBookedOfPoint(point.getId()))
                .thenThrow(new DeadlockLoserDataAccessException("deadlock", new SQLException("deadlock", "40P01")))
                .thenReturn(List.of(booked));
        when(reservation.databaseNow()).thenReturn(DB_NOW);
        when(reservation.release(any())).thenReturn(true);
        when(appointments.update(booked)).thenReturn(written);

        PointView view = useCase.execute(point.getId(), ANY_VERSION, newData(6), true);

        assertThat(view.point().isClosed()).isTrue();
        assertThat(meters.counter("yawar.appointments.tx.retries").count()).isEqualTo(1.0);
        verify(points, org.mockito.Mockito.times(2)).findById(point.getId());
        verify(events, org.mockito.Mockito.times(1)).cancelled(written);
    }

    @Test
    void aCloseWithAWrongIfMatchIsRefusedAtOnceAndNotRunAgain() {
        DonationPoint point = stored();

        assertThatThrownBy(() -> useCase.execute(point.getId(), v -> false, newData(6), true))
                .isInstanceOf(StalePointVersionException.class);

        // the attempt, and one read to see that the point is still open: no second attempt
        verify(points, org.mockito.Mockito.times(2)).findById(point.getId());
        verify(points, never()).save(any());
        verifyNoMoreInteractions(appointments, reservation, events);
    }

    @Test
    void aCloseThatLostTheRaceToAnotherCloseIsRunAgainAndAnswersLikeARepeatedClose() {
        DonationPoint point = stored();
        when(points.save(any())).thenThrow(new StalePointVersionException(point.getId()));

        // The first attempt fails on save because the other close committed first (the stored point, as the next read
        // finds it, is CLOSED): the second attempt answers like any repeated close.
        PointView view = useCase.execute(point.getId(), ANY_VERSION, newData(6), true);

        assertThat(view.point().isClosed()).isTrue();
        verify(points, org.mockito.Mockito.times(1)).save(any());
        verify(events, never()).cancelled(any());
    }

    @Test
    void whenTheRetriesRunOutTheCloseEndsInBusyTryAgain() {
        DonationPoint point = storedFreshEveryAttempt();
        when(appointments.lockFutureBookedOfPoint(point.getId()))
                .thenThrow(new DeadlockLoserDataAccessException("deadlock", new SQLException("deadlock", "40P01")));

        assertThatThrownBy(() -> useCase.execute(point.getId(), ANY_VERSION, newData(6), true))
                .isInstanceOf(BusyTryAgainException.class);

        verify(points, org.mockito.Mockito.times(RetryingTransaction.MAX_ATTEMPTS)).findById(point.getId());
        verifyNoMoreInteractions(events);
    }
}
