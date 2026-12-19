package ec.yawar.distribution.domain;

/**
 * How often a request may start again before it is FAILED.
 *
 * @param maxAttempts reservations that may go wrong
 * @param maxExpiries reservations in a row that may run out because nobody dispatched them
 */
public record RetryLimits(int maxAttempts, int maxExpiries) {

    public RetryLimits {
        if (maxAttempts < 1) {
            throw new IllegalArgumentException("max-attempts must be at least 1");
        }
        if (maxExpiries < 1) {
            throw new IllegalArgumentException("max-expiries must be at least 1");
        }
    }
}
