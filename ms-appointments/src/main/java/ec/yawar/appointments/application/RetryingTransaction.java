package ec.yawar.appointments.application;

import ec.yawar.appointments.application.port.out.TransactionFailureClassifier;
import ec.yawar.appointments.application.port.out.TransactionFailureClassifier.Kind;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionOperations;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Runs a unit of work as one short database transaction and repeats it, from the start and in a fresh transaction,
 * when it fails with a deadlock or a serialization failure (SQLSTATE 40P01, 40001): at most {@value #MAX_ATTEMPTS}
 * attempts with a short random pause, each retry counted in {@code yawar.appointments.tx.retries}. A lock that is
 * not available within the lock timeout is not retried: it ends in {@link BusyTryAgainException}, and so does a
 * retryable failure that is still there after the last attempt. Nothing has changed in both cases, so the caller may
 * repeat the request (the API answers 503 with Retry-After). Any other failure is passed on unchanged.
 *
 * <p>The work must not call the network, and must not run inside another transaction: with
 * {@code REQUIRES_NEW} (see {@link #requiresNew}) a caller that already holds a transaction would hold two pool
 * connections at once (ADR-048).
 *
 * <p>Used by booking, cancel and reschedule, and by closing a point (RN-04), which takes its locks in the opposite
 * order (point, then appointments) and so needs the same retry.
 */
final class RetryingTransaction {

    static final int MAX_ATTEMPTS = 3;

    private final TransactionOperations tx;
    private final TransactionFailureClassifier failures;
    private final Counter retries;

    RetryingTransaction(TransactionOperations tx, TransactionFailureClassifier failures, MeterRegistry meters) {
        this.tx = tx;
        this.failures = failures;
        this.retries = Counter.builder("yawar.appointments.tx.retries")
                .description("Transactions repeated after a serialization failure or a deadlock")
                .register(meters);
    }

    /** A template that starts a new transaction for every attempt, also when the caller already has one. */
    static TransactionOperations requiresNew(PlatformTransactionManager transactionManager) {
        TransactionTemplate template = new TransactionTemplate(transactionManager);
        template.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        return template;
    }

    <T> T run(Supplier<T> work) {
        for (int attempt = 1;; attempt++) {
            try {
                return tx.execute(status -> work.get());
            } catch (RuntimeException e) {
                Kind kind = failures.classify(e);
                if (kind == Kind.LOCK_TIMEOUT) {
                    throw new BusyTryAgainException(e);
                }
                if (kind != Kind.RETRYABLE) {
                    throw e;
                }
                if (attempt >= MAX_ATTEMPTS) {
                    // Still deadlocking or failing to serialize after the last attempt: nothing changed, so the
                    // caller may repeat the request (503 with Retry-After), exactly as for a lock timeout.
                    throw new BusyTryAgainException(e);
                }
                retries.increment();
                pause(attempt);
            }
        }
    }

    private static void pause(int attempt) {
        try {
            Thread.sleep(ThreadLocalRandom.current().nextLong(5, 25) * attempt);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException("interrupted while retrying a transaction", ie);
        }
    }
}
