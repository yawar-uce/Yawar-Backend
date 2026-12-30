package ec.yawar.analytics.application.model;

/** The Idempotency-Key of a request was already used with another body. */
public class IdempotencyKeyReusedException extends RuntimeException {

    public IdempotencyKeyReusedException() {
        super("The idempotency key was already used with another request");
    }
}
