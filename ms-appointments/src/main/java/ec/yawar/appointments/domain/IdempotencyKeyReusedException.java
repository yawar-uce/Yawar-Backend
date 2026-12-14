package ec.yawar.appointments.domain;

/**
 * The Idempotency-Key of a booking was already used by the same donor for a booking of another slot (422
 * idempotency-key-reused). A repeat of the same request (same key, same slot) is not an error: it returns the stored
 * appointment.
 */
public class IdempotencyKeyReusedException extends RuntimeException {

    public static final String ERROR_CODE = "idempotency-key-reused";

    public IdempotencyKeyReusedException() {
        super("the Idempotency-Key was already used for a booking of another slot");
    }

    public String code() {
        return ERROR_CODE;
    }
}
