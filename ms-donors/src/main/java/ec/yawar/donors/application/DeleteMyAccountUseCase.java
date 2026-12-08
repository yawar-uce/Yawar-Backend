package ec.yawar.donors.application;

import ec.yawar.donors.application.port.AccountDeletion;
import ec.yawar.donors.application.port.ConsentRepository;
import ec.yawar.donors.application.port.DonorRepository;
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
import org.springframework.transaction.annotation.Transactional;

/**
 * Deletes the caller's account by anonymization (HU-05 scenario 1, ADR-047): immediate, irreversible and in one
 * transaction that locks the donor first. Every active consent is revoked and announced with its own ConsentRevoked,
 * each with a newer version. Repeating the request deletes nothing more, but moves the time
 * before which a sign-in creates no profile. The Keycloak account is not touched (C-02).
 */
@Service
public class DeleteMyAccountUseCase {

    private final DonorRepository donors;
    private final ConsentRepository consents;
    private final AccountDeletion deletion;
    private final Outbox outbox;
    private final Clock clock;

    public DeleteMyAccountUseCase(DonorRepository donors, ConsentRepository consents, AccountDeletion deletion,
                                  Outbox outbox, Clock clock) {
        this.donors = donors;
        this.consents = consents;
        this.deletion = deletion;
        this.outbox = outbox;
        this.clock = clock;
    }

    /**
     * @param typedEmail   what the donor typed to confirm, may be null
     * @param accountEmail the email of the token, may be null
     */
    @Transactional
    public void execute(UserId userId, String typedEmail, String accountEmail) {
        if (typedEmail == null || accountEmail == null || accountEmail.isBlank()
                || !typedEmail.strip().equalsIgnoreCase(accountEmail.strip())) {
            throw new EmailNotConfirmedException();
        }
        deletion.lock(userId);
        var found = donors.findByUserId(userId);
        if (found.isEmpty()) {
            // Already deleted, or never had a profile: no sign-in made until now may create one.
            deletion.remember(userId, clock.instant());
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
        deletion.remember(userId, now);
    }

    /** The email typed is not the one of the account, or the token has none. Carries neither of them. */
    public static class EmailNotConfirmedException extends RuntimeException {
    }
}
