package ec.yawar.appointments.application;

import static ec.yawar.appointments.application.PointUseCaseFixtures.CLOCK;
import static ec.yawar.appointments.application.PointUseCaseFixtures.fixedData;
import static ec.yawar.appointments.application.PointUseCaseFixtures.mondays;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointType;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotGenerator;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class CreatePointUseCaseTest {

    private final DonationPointRepository points = mock(DonationPointRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final CreatePointUseCase useCase = new CreatePointUseCase(points, slots, new SlotGenerator(CLOCK),
            new FreeSlotWindow(slots, CLOCK, 7), CLOCK, 14);

    private void saveReturnsItsArgument() {
        when(points.save(any())).thenAnswer(i -> i.getArgument(0));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());
    }

    @Test
    void savesThePointThenGeneratesItsSlotsForTheHorizon() {
        saveReturnsItsArgument();

        PointView view = useCase.execute(fixedData());

        ArgumentCaptor<Collection<Slot>> generated = ArgumentCaptor.captor();
        InOrder order = inOrder(points, slots);
        order.verify(points).save(any(DonationPoint.class));
        order.verify(slots).saveAllIfAbsent(generated.capture());
        // Mondays 14 and 21 Dec 2026 are inside 14 days; 14 Dec 08:00-12:00 started before the fixed 10:00 clock
        // except the slots after 10:00 local (10:30, 11:00, 11:30), plus 8 slots on the 21st.
        assertThat(generated.getValue()).hasSize(3 + 8).allMatch(s -> s.pointId().equals(view.point().getId()));
        assertThat(view.point().getStatus().name()).isEqualTo("ACTIVE");
    }

    @Test
    void aTemporaryPointOnlyGetsSlotsInsideItsWindow() {
        saveReturnsItsArgument();
        PointData drive = new PointData(PointType.TEMPORARY, "UCE drive", "Campus", -0.2, -78.5,
                LocalDate.of(2026, 12, 21), LocalDate.of(2026, 12, 21), List.of(mondays()));

        useCase.execute(drive);

        ArgumentCaptor<Collection<Slot>> generated = ArgumentCaptor.captor();
        org.mockito.Mockito.verify(slots).saveAllIfAbsent(generated.capture());
        assertThat(generated.getValue()).hasSize(8);
    }

    private static PointData driveEndingOn(LocalDate validTo) {
        return new PointData(PointType.TEMPORARY, "UCE drive", "Campus", -0.2, -78.5, LocalDate.of(2026, 12, 1),
                validTo, List.of(mondays()));
    }

    @Test
    void aDriveThatAlreadyEndedIsRefusedAndNothingIsSaved() {
        // CLOCK is 2026-12-14 10:00 in Guayaquil.
        assertThatThrownBy(() -> useCase.execute(driveEndingOn(LocalDate.of(2026, 12, 13))))
                .isInstanceOf(InvalidPointException.class).hasMessageContaining("in the past");

        verifyNoInteractions(points, slots);
    }

    @Test
    void aDriveEndingTodayIsStillAccepted() {
        saveReturnsItsArgument();

        useCase.execute(driveEndingOn(LocalDate.of(2026, 12, 14)));

        org.mockito.Mockito.verify(points).save(any(DonationPoint.class));
    }

    @Test
    void todayIsTheLocalDateOfEcuadorNotTheUtcOne() {
        // 2026-12-15T03:00Z is still 22:00 on the 14th in Guayaquil; from 05:00Z the 14th is over.
        PointData endsOnThe14th = driveEndingOn(LocalDate.of(2026, 12, 14));
        saveReturnsItsArgument();
        CreatePointUseCase lateEvening = at("2026-12-15T04:59:59Z");
        lateEvening.execute(endsOnThe14th);
        org.mockito.Mockito.verify(points).save(any(DonationPoint.class));

        assertThatThrownBy(() -> at("2026-12-15T05:00:00Z").execute(endsOnThe14th))
                .isInstanceOf(InvalidPointException.class);
    }

    private CreatePointUseCase at(String instant) {
        java.time.Clock clock = java.time.Clock.fixed(java.time.Instant.parse(instant), java.time.ZoneOffset.UTC);
        return new CreatePointUseCase(points, slots, new SlotGenerator(clock), new FreeSlotWindow(slots, clock, 7),
                clock, 14);
    }

    @Test
    void aBrokenRuleBecomesInvalidPointAndNothingIsSaved() {
        PointData fixedWithWindow = new PointData(PointType.FIXED, "A", "B", -0.2, -78.5, LocalDate.of(2026, 12, 21),
                null, List.of(mondays()));
        PointData noType = new PointData(null, "A", "B", -0.2, -78.5, null, null, List.of(mondays()));
        PointData badSchedule = new PointData(PointType.FIXED, "A", "B", -0.2, -78.5, null, null,
                List.of(new PointData.ScheduleData(java.time.DayOfWeek.MONDAY, java.time.LocalTime.of(8, 0),
                        java.time.LocalTime.of(8, 45), 30, 4)));
        PointData noName = new PointData(PointType.FIXED, " ", "B", -0.2, -78.5, null, null, List.of(mondays()));

        for (PointData data : List.of(fixedWithWindow, noType, badSchedule, noName)) {
            assertThatThrownBy(() -> useCase.execute(data)).isInstanceOf(InvalidPointException.class);
        }
        verifyNoInteractions(points, slots);
    }
}
