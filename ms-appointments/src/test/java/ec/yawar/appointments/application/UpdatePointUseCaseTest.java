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

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.application.port.out.StalePointVersionException;
import ec.yawar.appointments.domain.DonationPoint;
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

    private final DonationPointRepository points = mock(DonationPointRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final UpdatePointUseCase useCase = new UpdatePointUseCase(points, slots,
            new SlotGenerator(CLOCK), new FreeSlotWindow(slots, CLOCK, 7), CLOCK, 14);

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
        assertThat(kept.getValue()).containsExactlyInAnyOrderElementsOf(upserted.getValue().stream().map(Slot::id).toList());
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
        DonationPoint drive = DonationPoint.create(PointType.TEMPORARY, "UCE drive", "Campus", new Location(-0.2, -78.5),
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
}
