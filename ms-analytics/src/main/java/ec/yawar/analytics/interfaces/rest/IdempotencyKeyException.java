package ec.yawar.analytics.interfaces.rest;

/** The Idempotency-Key header of a request is missing or cannot be a key. */
class IdempotencyKeyException extends RuntimeException {

    enum Reason { REQUIRED, INVALID }

    private final Reason reason;

    IdempotencyKeyException(Reason reason) {
        super("Idempotency-Key " + reason);
        this.reason = reason;
    }

    Reason reason() {
        return reason;
    }
}
