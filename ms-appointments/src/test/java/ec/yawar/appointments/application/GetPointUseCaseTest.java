package ec.yawar.appointments.application;

import static ec.yawar.appointments.application.PointUseCaseFixtures.CLOCK;
import static ec.yawar.appointments.application.PointUseCaseFixtures.NOW;
import static ec.yawar.appointments.application.PointUseCaseFixtures.fixedPoint;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class GetPointUseCaseTest {

    private final DonationPointRepository points = mock(DonationPointRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final GetPointUseCase useCase = new GetPointUseCase(points, new FreeSlotWindow(slots, CLOCK, 7), CLOCK);

    @Test
    void returnsAnOpenPointWithItsFreeSlotsToAnyone() {
        DonationPoint point = fixedPoint();
        Slot slot = Slot.open(new SlotId(UUID.randomUUID()), point.getId(), NOW.plusSeconds(3600), 4);
        when(points.findById(point.getId())).thenReturn(Optional.of(point));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of(point.getId(), List.of(slot)));

        PointView view = useCase.execute(point.getId(), false);

        assertThat(view.point()).isSameAs(point);
        assertThat(view.freeSlots()).containsExactly(slot);
    }

    @Test
    void aClosedPointIsNotFoundForADonorButVisibleToStaffWithoutSlots() {
        DonationPoint point = fixedPoint();
        point.close();
        when(points.findById(point.getId())).thenReturn(Optional.of(point));

        assertThatThrownBy(() -> useCase.execute(point.getId(), false)).isInstanceOf(PointNotFoundException.class);
        PointView staffView = useCase.execute(point.getId(), true);

        assertThat(staffView.point().isClosed()).isTrue();
        assertThat(staffView.freeSlots()).isEmpty();
        verifyNoInteractions(slots);
    }

    @Test
    void anUnknownPointIsNotFound() {
        PointId id = PointId.newId();
        when(points.findById(id)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> useCase.execute(id, true)).isInstanceOf(PointNotFoundException.class);
    }
}
