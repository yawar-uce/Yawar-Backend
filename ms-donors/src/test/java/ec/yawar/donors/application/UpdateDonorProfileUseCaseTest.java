package ec.yawar.donors.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.ProfileData;
import ec.yawar.donors.domain.Sex;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import java.time.Clock;
import java.time.LocalDate;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class UpdateDonorProfileUseCaseTest {

    private final DonorRepository donors = mock(DonorRepository.class);
    private final Outbox outbox = mock(Outbox.class);
    private final ProfileAudit audit = mock(ProfileAudit.class);
    private final UpdateDonorProfileUseCase useCase =
            new UpdateDonorProfileUseCase(donors, mock(ConsentRepository.class), outbox, Clock.systemUTC(), audit);

    private final UserId user = new UserId(UUID.randomUUID());
    private final ProfileData complete = new ProfileData(LocalDate.of(2000, 1, 1), Sex.MALE, null, null, null, null);

    @Test
    void savesTheNextVersion() {
        registered(Donor.register(user));
        when(donors.update(any(), anyLong())).thenReturn(true);

        DonorProfile saved = useCase.execute(user, v -> v == 0, complete);

        assertThat(saved.donor().version()).isEqualTo(1);
        assertThat(saved.donor().profileComplete()).isTrue();
        verify(outbox).append(any());
        verify(audit).record(eq(saved.donor().id()), eq(user), argThat(changes -> changes.size() == 2), any());
    }

    @Test
    void aSaveLostAgainstAnotherPublishesNothing() {
        registered(Donor.register(user));
        when(donors.update(any(), anyLong())).thenReturn(false);

        assertThatThrownBy(() -> useCase.execute(user, v -> v == 0, complete))
                .isInstanceOf(StaleProfileException.class);
        verify(outbox, never()).append(any());
        verifyNoInteractions(audit);
    }

    @Test
    void anotherVersionOrNoProfileIsRejected() {
        assertThatThrownBy(() -> useCase.execute(user, v -> true, complete))
                .isInstanceOf(DonorNotFoundException.class);
        registered(Donor.register(user));
        assertThatThrownBy(() -> useCase.execute(user, v -> v == 7, complete))
                .isInstanceOf(StaleProfileException.class);
        verify(donors, never()).update(any(), anyLong());
    }

    private void registered(Donor donor) {
        when(donors.findByUserId(user)).thenReturn(Optional.of(donor));
    }
}
