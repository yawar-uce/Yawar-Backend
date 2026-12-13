package ec.yawar.donors.application;

import ec.yawar.donors.application.port.AccountDeletion;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.domain.ConsentPurpose;
import ec.yawar.donors.domain.ConsentRevoked;
import ec.yawar.donors.domain.DonorId;
import ec.yawar.donors.domain.UserId;
import ec.yawar.platform.outbox.Outbox;
import ec.yawar.platform.outbox.OutboxMessage;
import java.time.Clock;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Deletes the caller's account (HU-05 scenario 1, ADR-047). First Keycloak is asked whether this account may be
 * deleted. Then the data is anonymized, immediately and irreversibly, in one transaction that locks the donor first:
 * every active consent is revoked and announced with its own ConsentRevoked, each with a newer version, and the
 * deletion of the Keycloak account is left pending. That is attempted after the commit
 * ({@link KeycloakAccountRemoval}). Repeating the request deletes nothing more, but moves the time before which a
 * sign-in creates no profile.
 */
@Service
public class DeleteMyAccountUseCase {

    private final DonorRepository donors;
    private final ConsentRepository consents;
    private final AccountDeletion deletion;
    private final Outbox outbox;
    private final Clock clock;
    private final IdentityAccounts identity;
    private final KeycloakAccountRemoval removal;
    private final TransactionOperations transaction;
    private final EligibilityService eligibility;

    public DeleteMyAccountUseCase(DonorRepository donors, ConsentRepository consents, AccountDeletion deletion,
                                  Outbox outbox, Clock clock, IdentityAccounts identity,
                                  KeycloakAccountRemoval removal, TransactionOperations transaction,
                                  EligibilityService eligibility) {
        this.donors = donors;
        this.consents = consents;
        this.deletion = deletion;
        this.outbox = outbox;
        this.clock = clock;
        this.identity = identity;
        this.removal = removal;
        this.transaction = transaction;
        this.eligibility = eligibility;
    }

    /**
     * @param userId       the subject of the validated token: the only account ever sent to Keycloak
     * @param typedEmail   what the donor typed to confirm, may be null
     * @param accountEmail the email of the token, may be null
     * @throws IdentityAccounts.UnavailableException if Keycloak cannot say whether the account may be deleted
     */
    public void execute(UserId userId, String typedEmail, String accountEmail) {
        if (typedEmail == null || accountEmail == null || accountEmail.isBlank()
                || !typedEmail.strip().equalsIgnoreCase(accountEmail.strip())) {
            throw new EmailNotConfirmedException();
        }
        // Outside the transaction: no database lock is held while Keycloak answers.
        if (!identity.mayBeDeleted(userId)) {
            throw new AccountNotDeletableException();
        }
        transaction.executeWithoutResult(status -> anonymize(userId));
        removal.attemptSoon(userId);
    }

    private void anonymize(UserId userId) {
        deletion.lock(userId);
        var found = donors.findByUserId(userId);
        if (found.isEmpty()) {
            // Already deleted, or never had a profile: no sign-in made until now may create one.
            Instant now = clock.instant();
            deletion.remember(userId, now);
            deletion.requestKeycloakDeletion(userId, null, now);
            return;
        }
        DonorId id = found.get().id();
        donors.lockForChange(id);
        // Read after the locks: a sign-in made while waiting for them is not newer than the deletion.
        Instant now = clock.instant();
        // DATA_PROCESSING is revoked last, so it carries the highest version: a consumer that drops older versions
        // still gets the revocation that covers every other one.
        for (ConsentPurpose purpose : List.of(ConsentPurpose.values()).reversed()) {
            Optional<Instant> revokedAt = consents.revokeActive(id, purpose, now);
            if (revokedAt.isPresent()) {
                long version = donors.bumpVersion(id);
                outbox.append(OutboxMessage.event(ChangeConsentUseCase.EVENT_TYPE, "donor", id.toString(), version,
                        new ConsentRevoked(id.value(), purpose, revokedAt.get())));
            }
        }
        deletion.anonymize(id, userId, now);
        // Last: the snapshot of the anonymized donor (no account, not eligible, profile incomplete) has the final version.
        eligibility.publish(id);
        deletion.remember(userId, now);
        deletion.requestKeycloakDeletion(userId, id, now);
    }

    /** Keycloak says the account comes from a directory, holds a staff role or is no donor. */
    public static class AccountNotDeletableException extends RuntimeException {
    }

    /** The email typed is not the one of the account, or the token has none. Carries neither of them. */
    public static class EmailNotConfirmedException extends RuntimeException {
    }
}
