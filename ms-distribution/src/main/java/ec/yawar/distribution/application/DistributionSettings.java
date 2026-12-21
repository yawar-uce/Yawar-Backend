package ec.yawar.distribution.application;

import java.time.Duration;

/**
 * Settings of the use cases ({@code yawar.distribution.*}).
 *
 * @param maxInFlight reservations sent to ms-inventory and not answered yet, at most. Its queue is FIFO: whatever is
 *                    already there goes before a later EMERGENCY
 * @param agingStep   how long a request waits before it goes up one priority level
 * @param maxAttempts reservations a request may ask for before it fails
 * @param sagaTimeout how long ms-inventory may take to answer a command, from when it left the outbox
 * @param batchSize   rows per transaction of the timeout sweep
 */
public record DistributionSettings(int maxInFlight, Duration agingStep, int maxAttempts, Duration sagaTimeout,
        int batchSize) {

    public DistributionSettings {
        if (maxInFlight < 1) {
            throw new IllegalArgumentException("max-in-flight must be at least 1");
        }
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("max-attempts must be at least 1");
        }
    }
}
