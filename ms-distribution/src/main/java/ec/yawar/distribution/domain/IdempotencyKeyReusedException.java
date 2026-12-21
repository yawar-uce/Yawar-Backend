package ec.yawar.distribution.domain;

/** The hospital already used that Idempotency-Key for a request with other data. Nothing was created. */
public class IdempotencyKeyReusedException extends RuntimeException {

    public static final String ERROR_CODE = "idempotency-key-reused";

    public IdempotencyKeyReusedException() {
        super(ERROR_CODE);
    }
}
