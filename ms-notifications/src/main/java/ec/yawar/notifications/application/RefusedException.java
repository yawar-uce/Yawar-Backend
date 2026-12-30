package ec.yawar.notifications.application;

import java.time.Duration;

/** A use case says no. The REST adapter gives each reason its status and its text. */
public class RefusedException extends RuntimeException {

    public enum Refusal {
        DONOR_NOT_READY, STALE_SETTINGS, TELEGRAM_NOT_LINKED, TELEGRAM_NOT_AVAILABLE, TELEGRAM_LINK_LIMIT,
        NOTIFICATION_NOT_FOUND, HOSPITAL_SITE_MISSING, HOSPITAL_SITE_INVALID, DONOR_NOT_FOUND,
        DONOR_NOT_REACHABLE, IDEMPOTENCY_KEY_REUSED, UNSUBSCRIBE_LIMIT
    }

    private final transient Refusal refusal;
    private final transient Duration retryAfter;

    public RefusedException(Refusal refusal) {
        this(refusal, null);
    }

    /** @param retryAfter when it makes sense to try again; null when it does not */
    public RefusedException(Refusal refusal, Duration retryAfter) {
        super(refusal.name(), null, false, false);
        this.refusal = refusal;
        this.retryAfter = retryAfter;
    }

    public Refusal refusal() {
        return refusal;
    }

    public Duration retryAfter() {
        return retryAfter;
    }
}
