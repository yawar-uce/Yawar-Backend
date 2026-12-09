package ec.yawar.donors.application;

import ec.yawar.donors.application.port.AccountDeletion;
import ec.yawar.donors.application.port.IdentityAccounts;
import ec.yawar.donors.application.port.ProfileAudit;
import ec.yawar.donors.domain.ProfileChange;
import ec.yawar.donors.domain.UserId;
import java.time.Clock;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionOperations;

/**
 * Removes from Keycloak the accounts whose data is already anonymized (ADR-047): once right after the deletion and then
 * by schedule until Keycloak confirms. Several replicas share the work: each claims its rows in the database, and
 * deleting twice is harmless. A failure is written to the audit of the donor, without personal data; logs say neither.
 */
@Service
@EnableScheduling
public class KeycloakAccountRemoval {

    static final String FAILED = "keycloakDeletionFailed";
    static final String COMPLETED = "keycloakDeletionCompleted";
    static final String REFUSED = "keycloakDeletionRefused";

    /** The service itself, in the audit. */
    private static final UserId NOBODY = new UserId(new UUID(0, 0));
    private static final int BATCH = 5;
    private static final Logger log = LoggerFactory.getLogger(KeycloakAccountRemoval.class);

    private final AccountDeletion deletion;
    private final IdentityAccounts identity;
    private final ProfileAudit audit;
    private final TransactionOperations transaction;
    private final Clock clock;

    public KeycloakAccountRemoval(AccountDeletion deletion, IdentityAccounts identity, ProfileAudit audit,
                                  TransactionOperations transaction, Clock clock) {
        this.deletion = deletion;
        this.identity = identity;
        this.audit = audit;
        this.transaction = transaction;
        this.clock = clock;
    }

    /** First attempt, off the request thread: the caller's answer does not wait for Keycloak. */
    Thread attemptSoon(UserId account) {
        return Thread.ofVirtual().name("keycloak-deletion").start(() -> safely(() ->
                deletion.claimKeycloakDeletions(account, clock.instant(), 1).forEach(pending -> remove(pending, false))));
    }

    @Scheduled(fixedDelayString = "${yawar.donors.keycloak.retry-interval:PT30S}",
            initialDelayString = "${yawar.donors.keycloak.retry-interval:PT30S}")
    public void retryDue() {
        safely(() -> deletion.claimKeycloakDeletions(null, clock.instant(), BATCH)
                .forEach(pending -> safely(() -> remove(pending, true))));
    }

    /** @param checkAgain on a retry, in case the account stopped being one that may be deleted */
    private void remove(AccountDeletion.PendingKeycloakDeletion pending, boolean checkAgain) {
        try {
            if (checkAgain && !identity.isDonorAccount(pending.account())) {
                finish(pending, REFUSED);
                log.error("A pending Keycloak deletion was dropped: the account is now federated, staff or not a donor");
                return;
            }
            identity.delete(pending.account());
        } catch (IdentityAccounts.UnavailableException e) {
            if (pending.attempt() == 1) {
                record(pending, FAILED);
            }
            log.warn("Keycloak account deletion still pending after attempt {} ({})", pending.attempt(), e.getMessage());
            return;
        }
        finish(pending, pending.attempt() > 1 ? COMPLETED : null);
    }

    /** Forgets the account, and writes the outcome once even if two replicas got here. */
    private void finish(AccountDeletion.PendingKeycloakDeletion pending, String outcome) {
        transaction.executeWithoutResult(status -> {
            if (deletion.completeKeycloakDeletion(pending.account()) && outcome != null) {
                record(pending, outcome);
            }
        });
    }

    private void record(AccountDeletion.PendingKeycloakDeletion pending, String what) {
        if (pending.donor() != null) {
            audit.record(pending.donor(), NOBODY, List.of(new ProfileChange(what, null)), clock.instant());
        }
    }

    /** The row stays and is claimed again later. The exception's message may carry values: only its type is logged. */
    private static void safely(Runnable work) {
        try {
            work.run();
        } catch (RuntimeException e) {
            log.warn("Keycloak account deletion not processed, it stays pending ({})", e.getClass().getSimpleName());
        }
    }
}
