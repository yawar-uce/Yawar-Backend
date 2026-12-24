package ec.yawar.notifications.application.delivery;

import java.time.Duration;

/**
 * How one try to send a message ended.
 *
 * @param error      code of the contract; null when it was sent. Never a text of the other side: it can hold the address
 * @param retryAfter what the other side asks to wait; null when it does not say
 */
public record Outcome(Result result, String error, Duration retryAfter) {

    public enum Result {
        SENT,
        /** Nobody knows, or not now: try again. */
        FAILED,
        /** Too fast: it does not count as a try. */
        SLOW_DOWN,
        /** It will never work with this address. */
        REFUSED
    }

    public static final String BLOCKED = "BLOCKED";

    public static Outcome sent() {
        return new Outcome(Result.SENT, null, null);
    }

    public static Outcome failed(String error) {
        return new Outcome(Result.FAILED, error, null);
    }

    public static Outcome slowDown(Duration retryAfter) {
        return new Outcome(Result.SLOW_DOWN, "RATE_LIMITED", retryAfter);
    }

    public static Outcome refused(String error) {
        return new Outcome(Result.REFUSED, error, null);
    }
}
