package ec.yawar.appointments.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.appointments.application.port.out.AppointmentReadRepository;
import ec.yawar.appointments.application.port.out.EligibilityRepository;
import ec.yawar.appointments.domain.Appointment;
import ec.yawar.appointments.domain.AppointmentId;
import ec.yawar.appointments.domain.AppointmentStatus;
import ec.yawar.appointments.domain.DonorId;
import ec.yawar.appointments.domain.Eligibility;
import ec.yawar.appointments.domain.PointId;
import ec.yawar.appointments.domain.Slot;
import ec.yawar.appointments.domain.SlotId;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

class AppointmentFacadeTest {

    private static final Instant START = Instant.parse("2090-03-04T19:00:00Z");

    private final BookingService booking = mock(BookingService.class);
    private final EligibilityRepository eligibilities = mock(EligibilityRepository.class);
    private final AppointmentReadRepository reads = mock(AppointmentReadRepository.class);
    private final AppointmentFacade facade = new AppointmentFacade(booking, eligibilities, reads);

    private final DonorId donor = new DonorId(UUID.randomUUID());
    private final String user = UUID.randomUUID().toString();
    private final PointId point = new PointId(UUID.randomUUID());
    private final Slot slot = Slot.open(new SlotId(UUID.randomUUID()), point, START, 4);

    private void callerIsKnown() {
        when(eligibilities.findByUserId(user))
                .thenReturn(Optional.of(new Eligibility(donor, user, true, null, true, 1)));
    }

    private AppointmentView view(AppointmentId id, long version) {
        return new AppointmentView(id, slot.id(), point, "Cruz Roja", "Av. Colombia", START, AppointmentStatus.BOOKED,
                null, version);
    }

    @Test
    void bookReturnsTheViewReadAfterTheTransactionNotTheDomainObject() {
        Appointment booked = Appointment.book(donor, slot);
        when(booking.book(user, slot.id(), "key-12345")).thenReturn(booked);
        AppointmentView stored = view(booked.getId(), 0);
        when(reads.findByIdAndDonor(booked.getId(), donor)).thenReturn(Optional.of(stored));

        assertThat(facade.book(user, slot.id(), "key-12345")).isSameAs(stored);
    }

    @Test
    void rescheduleReturnsTheViewWithTheNewVersion() {
        Appointment moved = Appointment.restore(new AppointmentId(UUID.randomUUID()), donor, slot.id(), point, START,
                AppointmentStatus.BOOKED, null, 3);
        when(booking.reschedule(user, moved.getId(), slot.id(), 2)).thenReturn(moved);
        when(reads.findByIdAndDonor(moved.getId(), donor)).thenReturn(Optional.of(view(moved.getId(), 3)));

        assertThat(facade.reschedule(user, moved.getId(), slot.id(), 2).version()).isEqualTo(3);
    }

    @Test
    void cancelDelegatesAndReturnsNothing() {
        AppointmentId id = new AppointmentId(UUID.randomUUID());

        facade.cancel(user, id);

        verify(booking).cancel(user, id);
    }

    @Test
    void mineAsksForOneExtraRowToKnowWhetherThereIsANextPage() {
        callerIsKnown();
        List<AppointmentView> rows = IntStream.range(0, 3)
                .mapToObj(i -> view(new AppointmentId(UUID.randomUUID()), i)).toList();
        when(reads.findByDonor(donor, 3, 4L)).thenReturn(rows);

        AppointmentPage page = facade.mine(user, 2, 2);

        assertThat(page.items()).containsExactlyElementsOf(rows.subList(0, 2));
        assertThat(page.hasNext()).isTrue();
        assertThat(page.page()).isEqualTo(2);
        assertThat(page.size()).isEqualTo(2);
    }

    @Test
    void mineOnTheLastPageHasNoNext() {
        callerIsKnown();
        List<AppointmentView> rows = List.of(view(new AppointmentId(UUID.randomUUID()), 0));
        when(reads.findByDonor(donor, 21, 0L)).thenReturn(rows);

        AppointmentPage page = facade.mine(user, 0, 20);

        assertThat(page.items()).isEqualTo(rows);
        assertThat(page.hasNext()).isFalse();
    }

    @Test
    void mineOfAnUnknownCallerIsAnEmptyPageWithoutQueryingAppointments() {
        when(eligibilities.findByUserId(user)).thenReturn(Optional.empty());

        AppointmentPage page = facade.mine(user, 0, 20);

        assertThat(page.items()).isEmpty();
        assertThat(page.hasNext()).isFalse();
        verifyNoInteractions(reads);
    }

    @Test
    void mineRefusesPagesOutOfRange() {
        assertThatThrownBy(() -> facade.mine(user, -1, 20)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> facade.mine(user, 0, 0)).isInstanceOf(IllegalArgumentException.class);
        assertThatThrownBy(() -> facade.mine(user, 0, AppointmentFacade.MAX_PAGE_SIZE + 1))
                .isInstanceOf(IllegalArgumentException.class);
        verify(reads, org.mockito.Mockito.never()).findByDonor(any(), anyInt(), anyLong());
    }

    @Test
    void oneIsFilteredByTheCallersDonorSoAForeignIdIsNotFound() {
        callerIsKnown();
        AppointmentId id = new AppointmentId(UUID.randomUUID());
        when(reads.findByIdAndDonor(id, donor)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> facade.one(user, id)).isInstanceOf(AppointmentNotFoundException.class);
    }

    @Test
    void oneOfAnUnknownCallerIsNotFoundWithoutQueryingAppointments() {
        when(eligibilities.findByUserId(user)).thenReturn(Optional.empty());

        assertThatThrownBy(() -> facade.one(user, new AppointmentId(UUID.randomUUID())))
                .isInstanceOf(AppointmentNotFoundException.class);
        verifyNoInteractions(reads);
    }

    @Test
    void oneReturnsTheOwnersAppointment() {
        callerIsKnown();
        AppointmentView mine = view(new AppointmentId(UUID.randomUUID()), 5);
        when(reads.findByIdAndDonor(mine.id(), donor)).thenReturn(Optional.of(mine));

        assertThat(facade.one(user, mine.id())).isSameAs(mine);
    }
}
