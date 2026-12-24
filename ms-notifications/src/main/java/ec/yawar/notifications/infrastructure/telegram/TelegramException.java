package ec.yawar.notifications.infrastructure.telegram;

import java.time.Duration;

/**
 * Telegram did not do what it was asked. It has no cause and no address: the address of every call holds the token of the
 * bot, and the exceptions of the HTTP client write it in their text.
 */
class TelegramException extends RuntimeException {

    enum Kind { RATE_LIMITED, BLOCKED, REJECTED, UNAVAILABLE }

    private final Kind kind;
    private final transient Duration retryAfter;

    /** @param retryAfter what Telegram asks to wait; null when it does not say */
    TelegramException(Kind kind, Duration retryAfter) {
        super("Telegram: " + kind, null, false, false);
        this.kind = kind;
        this.retryAfter = retryAfter;
    }

    Kind kind() {
        return kind;
    }

    Duration retryAfter() {
        return retryAfter;
    }
}
