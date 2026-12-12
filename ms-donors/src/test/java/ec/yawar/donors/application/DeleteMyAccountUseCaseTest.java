package ec.yawar.donors.application;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

import ec.yawar.donors.application.port.AccountDeletion;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.ConsentRevoked;
import ec.yawar.donors.domain.Donor;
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
import org.springframework.transaction.support.TransactionOperations;

class DeleteMyAccountUseCaseTest {

    private final DonorRepository donors = mock(DonorRepository.class);
    private final ConsentRepository consents = mock(ConsentRepository.class);
    private final AccountDeletion deletion = mock(AccountDeletion.class);
    private final Outbox outbox = mock(Outbox.class);
    private final IdentityAccounts identity = mock(IdentityAccounts.class);
    private final KeycloakAccountRemoval removal = mock(KeycloakAccountRemoval.class);
    private final EligibilityService eligibility = mock(EligibilityService.class);
    private final Instant now = Instant.parse("2026-12-08T10:00:00Z");
    private final DeleteMyAccountUseCase useCase = new DeleteMyAccountUseCase(donors, consents, deletion, outbox,
            Clock.fixed(now, ZoneOffset.UTC), identity, removal, TransactionOperations.withoutTransaction(),
            eligibility);
    private final UserId user = new UserId(UUID.randomUUID());
    private final Donor donor = Donor.register(user);

    @Test
    void anEmailThatDoesNotConfirmTheAccountChangesNothing() {
        String[][] typedAndAccount = {
                {null, "ana@example.test"}, {"", "ana@example.test"}, {"eva@example.test", "ana@example.test"},
                {"ana@example.test", null}, {"", ""}, {" ", " "}, {null, null}};

        for (String[] pair : typedAndAccount) {
            assertThatThrownBy(() -> useCase.execute(user, pair[0], pair[1]))
                    .isInstanceOf(DeleteMyAccountUseCase.EmailNotConfirmedException.class)
                    .hasMessage(null);
        }

        verifyNoInteractions(donors, consents, deletion, outbox, identity, removal, eligibility);
    }

    @Test
    void anAccountKeycloakProtectsChangesNothing() {
        when(identity.mayBeDeleted(user)).thenReturn(false);

        assertThatThrownBy(() -> useCase.execute(user, "ana@example.test", "ana@example.test"))
                .isInstanceOf(DeleteMyAccountUseCase.AccountNotDeletableException.class);

        verifyNoInteractions(donors, consents, deletion, outbox, removal);
    }

    @Test
    void whenKeycloakCannotBeAskedNothingChanges() {
        when(identity.mayBeDeleted(user)).thenThrow(new IdentityAccounts.UnavailableException("HTTP 500"));

        assertThatThrownBy(() -> useCase.execute(user, "ana@example.test", "ana@example.test"))
                .isInstanceOf(IdentityAccounts.UnavailableException.class);

        verifyNoInteractions(donors, consents, deletion, outbox, removal);
    }

    @Test
    void theDonorIsLockedFirstAndEveryRevocationCarriesItsOwnVersion() {
        when(identity.mayBeDeleted(user)).thenReturn(true);
        when(donors.findByUserId(user)).thenReturn(Optional.of(donor));
        when(consents.revokeActive(donor.id(), ConsentPurpose.COMMUNICATIONS, now)).thenReturn(Optional.of(now));
        when(consents.revokeActive(donor.id(), ConsentPurpose.DATA_PROCESSING, now)).thenReturn(Optional.of(now));
        when(donors.bumpVersion(donor.id())).thenReturn(4L, 5L);

        useCase.execute(user, "  ANA@Example.test ", "ana@example.test");

        var order = inOrder(identity, deletion, donors, consents, eligibility, removal);
        order.verify(identity).mayBeDeleted(user);
        order.verify(deletion).lock(user);
        order.verify(donors).lockForChange(donor.id());
        order.verify(consents).revokeActive(donor.id(), ConsentPurpose.COMMUNICATIONS, now);
        order.verify(consents).revokeActive(donor.id(), ConsentPurpose.DATA_PROCESSING, now);
        order.verify(deletion).anonymize(donor.id(), user, now);
        // The snapshot of the anonymized donor is read after the last change, and so carries the final version.
        order.verify(eligibility).publish(donor.id());
        order.verify(deletion).remember(user, now);
        order.verify(deletion).requestKeycloakDeletion(user, donor.id(), now);
        order.verify(removal).attemptSoon(user);

        ArgumentCaptor<OutboxMessage> sent = ArgumentCaptor.forClass(OutboxMessage.class);
        verify(outbox, times(2)).append(sent.capture());
        assertThat(sent.getAllValues()).extracting(OutboxMessage::eventType).containsOnly("donors.consent.revoked");
        assertThat(sent.getAllValues()).extracting(OutboxMessage::aggregateVersion).containsExactly(4L, 5L);
        assertThat(sent.getAllValues()).extracting(m -> ((ConsentRevoked) m.payload()).purpose())
                .containsExactly(ConsentPurpose.COMMUNICATIONS, ConsentPurpose.DATA_PROCESSING);
    }

    @Test
    void withoutAProfileTheDeletionIsRememberedAndTheAccountStillRemoved() {
        when(identity.mayBeDeleted(user)).thenReturn(true);
        when(donors.findByUserId(user)).thenReturn(Optional.empty());

        useCase.execute(user, "ana@example.test", "ana@example.test");

        verify(deletion).remember(user, now);
        verify(deletion).requestKeycloakDeletion(user, null, now);
        verify(removal).attemptSoon(user);
        verify(deletion, never()).anonymize(any(), any(), any());
        verifyNoInteractions(consents, outbox, eligibility);
    }
}
