package ec.yawar.donors.application;

import static ec.yawar.donors.domain.ConsentPurpose.COMMUNICATIONS;
import static ec.yawar.donors.domain.ConsentPurpose.DATA_PROCESSING;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.domain.Consent;
import ec.yawar.donors.domain.ConsentGranted;
import ec.yawar.donors.domain.ConsentNotRevocableException;
import ec.yawar.donors.domain.ConsentRevoked;
import ec.yawar.donors.domain.Donor;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mockito.InOrder;

class ChangeConsentUseCaseTest {

    private static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");

    private final DonorRepository donors = mock(DonorRepository.class);
    private final ConsentRepository consents = mock(ConsentRepository.class);
    private final Outbox outbox = mock(Outbox.class);
    private final ChangeConsentUseCase useCase = new ChangeConsentUseCase(donors, consents, outbox,
            Clock.fixed(NOW, ZoneOffset.UTC), "2026-2");

    private final UserId user = new UserId(UUID.randomUUID());
    private final Donor donor = Donor.register(user);
    private final DonorId id = donor.id();

    @Test
    void aNewGrantMovesTheVersionAndPublishesItWithThatVersion() {
        registered();
        Consent consent = Consent.grant(COMMUNICATIONS, "2026-2", NOW);
        when(consents.grantIfAbsent(id, consent)).thenReturn(true);
        when(donors.bumpVersion(id)).thenReturn(5L);

        DonorProfile result = useCase.execute(user, COMMUNICATIONS, true);

        assertThat(result.donor().version()).isEqualTo(5);
        InOrder order = inOrder(donors, consents);
        order.verify(donors).lockForChange(id);
        order.verify(consents).grantIfAbsent(id, consent);
        order.verify(donors).bumpVersion(id);
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        assertThat(message.getValue().routingKey()).isEqualTo("donors.consent.granted");
        assertThat(message.getValue().aggregateId()).isEqualTo(id.toString());
        assertThat(message.getValue().aggregateVersion()).isEqualTo(5);
        assertThat(message.getValue().payload())
                .isEqualTo(new ConsentGranted(id.value(), COMMUNICATIONS, "2026-2", NOW));
    }

    @Test
    void theGrantInstantIsCutToMicrosecondsSoTheEventAndTheStoredRowAgree() {
        Instant nanos = Instant.parse("2026-12-08T10:00:00.123456789Z");
        Instant micros = Instant.parse("2026-12-08T10:00:00.123456Z");
        var preciseClock = new ChangeConsentUseCase(donors, consents, outbox, Clock.fixed(nanos, ZoneOffset.UTC),
                "2026-2");
        registered();
        when(consents.grantIfAbsent(id, Consent.grant(COMMUNICATIONS, "2026-2", micros))).thenReturn(true);
        when(donors.bumpVersion(id)).thenReturn(5L);

        preciseClock.execute(user, COMMUNICATIONS, true);

        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox).append(message.capture());
        assertThat(message.getValue().payload())
                .isEqualTo(new ConsentGranted(id.value(), COMMUNICATIONS, "2026-2", micros));
    }

    @Test
    void aRevocationPublishesTheStoredDateAndTheNewVersion() {
        registered();
        Instant stored = NOW.plusSeconds(3);
        when(consents.revokeActive(id, COMMUNICATIONS, NOW)).thenReturn(Optional.of(stored));
        when(donors.bumpVersion(id)).thenReturn(5L);

        DonorProfile result = useCase.execute(user, COMMUNICATIONS, false);

        assertThat(result.donor().version()).isEqualTo(5);
        ArgumentCaptor<OutboxMessage> message = ArgumentCaptor.forClass(OutboxMessage.class);
        InOrder order = inOrder(donors, consents, outbox);
        order.verify(donors).lockForChange(id);
        order.verify(consents).revokeActive(id, COMMUNICATIONS, NOW);
        order.verify(donors).bumpVersion(id);
        order.verify(outbox).append(message.capture());
        assertThat(message.getValue().routingKey()).isEqualTo("donors.consent.revoked");
        assertThat(message.getValue().aggregateId()).isEqualTo(id.toString());
        assertThat(message.getValue().aggregateVersion()).isEqualTo(5);
        assertThat(message.getValue().payload()).isEqualTo(new ConsentRevoked(id.value(), COMMUNICATIONS, stored));
    }

    @Test
    void askingForTheCurrentStateChangesNothing() {
        registered();
        when(consents.grantIfAbsent(any(), any())).thenReturn(false);
        when(consents.revokeActive(id, COMMUNICATIONS, NOW)).thenReturn(Optional.empty());

        assertThat(useCase.execute(user, COMMUNICATIONS, true).donor().version()).isEqualTo(4);
        assertThat(useCase.execute(user, COMMUNICATIONS, false).donor().version()).isEqualTo(4);

        verify(donors, never()).bumpVersion(any());
        verifyNoInteractions(outbox);
    }

    @Test
    void theDataProcessingConsentCannotBeRevoked() {
        assertThatThrownBy(() -> useCase.execute(user, DATA_PROCESSING, false))
                .isInstanceOf(ConsentNotRevocableException.class);

        verifyNoInteractions(donors, consents, outbox);
    }

    @Test
    void withoutAProfileThereIsNothingToChange() {
        assertThatThrownBy(() -> useCase.execute(user, COMMUNICATIONS, true))
                .isInstanceOf(DonorNotFoundException.class);

        verifyNoInteractions(consents, outbox);
    }

    /** A donor at version 4. */
    private void registered() {
        when(donors.findByUserId(user)).thenReturn(Optional.of(donor));
        when(donors.findById(id)).thenReturn(Optional.of(donor.atVersion(4)));
        when(donors.lockForChange(id)).thenReturn(4L);
    }
}
