package ec.yawar.appointments.application;

import static ec.yawar.appointments.application.PointUseCaseFixtures.CLOCK;
import static ec.yawar.appointments.application.PointUseCaseFixtures.NOW;
import static ec.yawar.appointments.application.PointUseCaseFixtures.fixedPoint;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoMoreInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.DonationPointRepository;
import ec.yawar.appointments.application.port.out.SlotRepository;
import ec.yawar.appointments.domain.DonationPoint;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;

class ListPointsUseCaseTest {

    private final DonationPointRepository points = mock(DonationPointRepository.class);
    private final SlotRepository slots = mock(SlotRepository.class);
    private final ListPointsUseCase useCase = new ListPointsUseCase(points,
            new FreeSlotWindow(slots, CLOCK, 7), CLOCK);

    private static Slot slotOf(DonationPoint p, int hours) {
        return Slot.open(new SlotId(UUID.randomUUID()), p.getId(), NOW.plusSeconds(3600L * hours), 4);
    }

    @Test
    void loadsTheSlotsOfTheWholePageWithOneQuery() {
        DonationPoint a = fixedPoint();
        DonationPoint b = fixedPoint();
        Slot slotA = slotOf(a, 1);
        when(points.findOpenForBooking(NOW, 3, 0)).thenReturn(List.of(a, b));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of(a.getId(), List.of(slotA)));

        PointPage page = useCase.execute(0, 2);

        assertThat(page.hasNext()).isFalse();
        assertThat(page.items()).hasSize(2);
        assertThat(page.items().get(0).freeSlots()).containsExactly(slotA);
        assertThat(page.items().get(1).freeSlots()).isEmpty();
        verify(slots, times(1)).findFreeForPoints(any(), any(), any());
        verify(points, times(1)).findOpenForBooking(NOW, 3, 0);
    }

    @Test
    void theSlotWindowRunsFromNowToTheEndOfTheSeventhLocalDay() {
        DonationPoint a = fixedPoint();
        when(points.findOpenForBooking(NOW, 21, 0)).thenReturn(List.of(a));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());

        useCase.execute(0, 20);

        ArgumentCaptor<Instant> from = ArgumentCaptor.forClass(Instant.class);
        ArgumentCaptor<Instant> to = ArgumentCaptor.forClass(Instant.class);
        verify(slots).findFreeForPoints(any(), from.capture(), to.capture());
        assertThat(from.getValue()).isEqualTo(NOW);
        // Monday 14 Dec + 7 days = Monday 21 Dec 00:00 in Guayaquil = 05:00 UTC
        assertThat(to.getValue()).isEqualTo(Instant.parse("2026-12-21T05:00:00Z"));
    }

    @Test
    void anExtraRowMeansThereIsANextPageAndIsNotReturned() {
        DonationPoint a = fixedPoint();
        DonationPoint b = fixedPoint();
        DonationPoint c = fixedPoint();
        when(points.findOpenForBooking(NOW, 3, 4)).thenReturn(List.of(a, b, c));
        when(slots.findFreeForPoints(any(), any(), any())).thenReturn(Map.of());

        PointPage page = useCase.execute(2, 2);

        assertThat(page.hasNext()).isTrue();
        assertThat(page.items()).extracting(v -> v.point()).containsExactly(a, b);
        assertThat(page.page()).isEqualTo(2);
    }

    @Test
    void anEmptyPageAsksForNoSlots() {
        when(points.findOpenForBooking(NOW, 21, 0)).thenReturn(List.of());

        PointPage page = useCase.execute(0, 20);

        assertThat(page.items()).isEmpty();
        verifyNoMoreInteractions(slots);
    }

    @Test
    void rejectsAPageSizeAboveTheLimit() {
        assertThatThrownBy(() -> useCase.execute(0, 51)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> useCase.execute(0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> useCase.execute(-1, 10)).isInstanceOf(IllegalArgumentException.class);
        verifyNoMoreInteractions(points);
    }
}
