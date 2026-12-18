package ec.yawar.distribution.application;

import java.time.Duration;

/**
 * Settings of the use cases ({@code yawar.distribution.*}).
 *
 * @param maxInFlight reservations sent to ms-inventory and not answered yet, at most. Its queue is FIFO: whatever is
 *                    already there goes before a later EMERGENCY
 * @param agingStep   how long a request waits before it goes up one priority level
 */
public record DistributionSettings(int maxInFlight, Duration agingStep) {

    public DistributionSettings {
        if (maxInFlight < 1) {
            throw new IllegalArgumentException("max-in-flight must be at least 1");
        }
    }
}
